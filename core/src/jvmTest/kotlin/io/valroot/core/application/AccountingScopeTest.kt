package io.valroot.core.application

import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Rational
import io.valroot.core.model.SourceRecordId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.RawObservation
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.Store
import io.valroot.core.storage.sha256
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountingScopeTest {
    @Test fun sourceJobsMatchAddressAndAccountWithoutInventingAcceptance() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            val address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"
            val target =
                TrackingTarget(
                    TrackingTargetId("target"),
                    first,
                    TargetIdentity(NetworkId("bitcoin-mainnet"), "address", address),
                    TargetRole.LEAF,
                    "Watch",
                )
            app.accounts.saveTarget(target)
            assertNull(
                app.sources
                    .scanJobs(target.id)
                    .single()
                    .job,
            )
            db.execute(
                "INSERT INTO sync_jobs VALUES (?, 'esplora:fixture', ?, ?, NULL, NULL, ?, 0, 0, 0, 0, ?, ?, NULL, ?, NULL)",
                listOf("bitcoin-1-${sha256(address).take(16)}", "bitcoin-mainnet", first.value, "COMPLETED", "2", "COMPLETE", "provider"),
            )
            val job =
                app.sources
                    .scanJobs(target.id)
                    .single()
                    .job!!
            assertEquals("COMPLETED", job.state)
            assertEquals(2, job.pages)
            assertEquals("COMPLETE", job.coverage)
            assertEquals("provider", job.provider)
            db.execute("UPDATE sync_jobs SET account=?", listOf(second.value))
            assertNull(
                app.sources
                    .scanJobs(target.id)
                    .single()
                    .job,
            )
        }
    }

    @Test fun savedEvidenceIsScopedBoundedAndContainsRevisionMetadata() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            val store = Store(db)
            val payload = "fixture transaction"
            repeat(11) { index ->
                store.ingest(
                    RawObservation(
                        "source:own",
                        "bitcoin",
                        "txid",
                        "bitcoin-mainnet",
                        "provider",
                        "2024-01-${(index + 1).toString().padStart(2, '0')}T00:00:00Z",
                        payload,
                        "v1",
                        sha256(payload),
                        "private-context",
                    ),
                )
            }
            ActivityRepository(db).save(activity("own", 1, listOf(movement("own", first, "1")), false, "decoder"))
            val record = app.sources.evidence(ActivityId("own"), selected)!!.single()
            assertEquals("bitcoin-mainnet", record.network)
            assertEquals(10, record.observations.size)
            assertEquals("2024-01-11T00:00:00Z", record.observations.first().retrievedAt)
            assertEquals("provider", record.observations.first().source)
            assertEquals(sha256(payload), record.observations.first().checksum)
            assertTrue(record.hasMoreObservations)
            app.accounts.savePortfolio(Portfolio(PortfolioId("other-scope"), "Other", "USD", accountIds = setOf(second)))
            assertNull(app.sources.evidence(ActivityId("own"), PortfolioId("other-scope")))
        }
    }

    @Test fun effectiveActivityLookupRespectsPortfolioScope() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            buy(app, "other", second, "USD")
            assertEquals(
                ActivityId("own"),
                app.accounting
                    .effectiveActivity(ActivityId("own"), selected)
                    ?.activity
                    ?.id,
            )
            assertNull(app.accounting.effectiveActivity(ActivityId("other"), selected))
            assertEquals(
                ActivityId("other"),
                app.accounting
                    .effectiveActivity(ActivityId("other"))
                    ?.activity
                    ?.id,
            )
            assertNull(app.accounting.effectiveActivity(ActivityId("missing"), selected))
            repeat(55) { buy(app, "recent-$it", first, "USD") }
            val acquisitions =
                app.accounting.effectiveActivities(
                    setOf(ActivityId("own"), ActivityId("other"), ActivityId("missing")),
                    selected,
                )
            assertEquals(setOf(ActivityId("own")), acquisitions.keys)
            assertEquals(ActivityId("own"), acquisitions.getValue(ActivityId("own")).activity.id)
            assertTrue(app.accounting.effectiveActivities(emptySet(), selected).isEmpty())
        }
    }

    private val btc = AssetId("bitcoin:btc")
    private val first = AccountId("first")
    private val second = AccountId("second")
    private val destination = AccountId("destination")
    private val selected = PortfolioId("selected")

    @Test fun unrelatedOwnerMissingOrForeignQuoteDoesNotSuppressSelectedInventory() {
        listOf(null, "EUR", "invalid").forEach { otherQuote ->
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setup(db)
                buy(app, "own", first, "USD")
                buy(app, "other", second, otherQuote?.let { if (it == "invalid") "USD" else it })
                if (otherQuote == "invalid") {
                    db.execute("UPDATE accounting_treatments SET quote_asset=NULL WHERE activity_id='other'")
                }
                val view = app.accounting.report(selected)
                assertEquals(
                    Rational.of("10"),
                    view.report.lots
                        .single()
                        .basis,
                )
                assertTrue(view.missingTreatments.isEmpty())
                assertTrue(view.invalidTreatments.isEmpty())
                // The default view must also keep separate owners' completeness pools independent.
                assertEquals(
                    Rational.of("10"),
                    app
                        .accounting
                        .report()
                        .report.lots
                        .single { it.account == first }
                        .basis,
                )
            }
        }
    }

    @Test fun reportBatchesOnlyOwnerReplayActivitiesAndKeepsCrossOwnerMovementAssets() {
        BundledSqliteDatabase(":memory:").use { underlying ->
            val queries = mutableListOf<Pair<String, List<String?>>>()
            val db =
                object : SqliteDatabase by underlying {
                    override fun query(
                        sql: String,
                        arguments: List<String?>,
                    ): List<List<String?>> {
                        queries.add(sql to arguments)
                        return underlying.query(sql, arguments)
                    }
                }
            val app = setup(db)
            buy(app, "own", first, "USD")
            buy(app, "unrelated", second, "USD")
            val crossAsset = AssetId("token:cross-owner")
            val unrelatedAsset = AssetId("token:unrelated")
            app.transactions.saveManualActivity(
                activity(
                    "cross",
                    2,
                    listOf(
                        movement("out", first, "-1"),
                        movement("in", second, "1").copy(amount = AtomicAmount(crossAsset, ExactInteger.parse("1"))),
                    ),
                ),
            )
            app.transactions.saveManualActivity(
                activity(
                    "outside",
                    2,
                    listOf(movement("outside", second, "1").copy(amount = AtomicAmount(unrelatedAsset, ExactInteger.parse("1")))),
                ),
            )
            app.accounts.savePortfolio(Portfolio(selected, "Destination", "USD", accountIds = setOf(destination)))
            queries.clear()
            app.accounting.report(selected)
            val treatmentQueries = queries.filter { "FROM accounting_treatments" in it.first }
            assertEquals(setOf("own", "cross"), treatmentQueries.flatMap { it.second }.toSet())
            val metadataQueries = queries.filter { "FROM market_metadata WHERE asset_id IN" in it.first }
            assertEquals(setOf(btc.value, crossAsset.value), metadataQueries.flatMap { it.second }.toSet())
        }
    }

    @Test fun consumedAcquisitionRemainsAccessibleAfterTransferredLotIsFullySold() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "source-buy", first, "USD")
            buy(app, "unrelated-buy", second, "USD")
            transfer(app, first, destination)
            app.transactions.saveManualActivity(activity("sale", 3, listOf(movement("sale", destination, "-1"))))
            app.accounting.saveTreatments(ActivityId("sale"), listOf(Treatment.Dispose(EventId("sale"), quote("USD"))))
            app.transactions.saveManualActivity(activity("other-sale", 3, listOf(movement("other-sale", second, "-1"))))
            app.accounting.saveTreatments(ActivityId("other-sale"), listOf(Treatment.Dispose(EventId("other-sale"), quote("USD"))))
            app.accounts.savePortfolio(Portfolio(selected, "Destination", "USD", accountIds = setOf(destination)))
            val report = app.accounting.report(selected).report
            assertTrue(report.lots.isEmpty())
            val acquisitionId =
                requireNotNull(
                    report.disposals
                        .single()
                        .consumed
                        .single()
                        .acquisitionActivityId,
                )
            assertEquals(ActivityId("source-buy"), acquisitionId)
            assertNull(app.accounting.effectiveActivity(acquisitionId, selected))
            val outside =
                app.accounting
                    .report()
                    .report.disposals
                    .single { it.activityId == ActivityId("other-sale") }
            val acquisitions =
                app.accounting.consumedAcquisitions(
                    report.disposals + outside,
                    selected,
                )
            assertEquals(setOf(acquisitionId), acquisitions.keys)
            assertEquals(1L, acquisitions.getValue(acquisitionId).activity.occurredAtEpochMillis)
            assertTrue(app.accounting.consumedAcquisitions(listOf(outside), selected).isEmpty())
            assertTrue(app.accounting.consumedAcquisitions(emptyList(), selected).isEmpty())
        }
    }

    @Test fun destinationPortfolioReplaysSameOwnerSourceLots() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            transfer(app, first, destination)
            app.accounts.savePortfolio(Portfolio(selected, "Destination", "USD", accountIds = setOf(destination)))
            val view = app.accounting.report(selected)
            val lot = view.report.lots.single()
            assertEquals(destination, lot.account)
            assertEquals(Rational.of("10"), lot.basis)
            assertEquals(1L, lot.acquiredAt)
            assertTrue(view.invalidTreatments.isEmpty())
        }
    }

    @Test fun destinationPortfolioKeepsUnclassifiedAndCurrencyMismatchedSourceLots() {
        listOf(null, "EUR").forEach { sourceQuote ->
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setup(db)
                buy(app, "source", first, sourceQuote)
                transfer(app, first, destination)
                app.accounts.savePortfolio(Portfolio(selected, "Destination", "USD", accountIds = setOf(destination)))
                val view = app.accounting.report(selected)
                if (sourceQuote == null) {
                    // Unclassified, the source is bought at its market value; without a saved price the basis is unknown.
                    assertTrue(view.missingTreatments.isEmpty())
                    assertTrue(view.invalidTreatments.isEmpty())
                    assertTrue(view.currencyMismatch.isEmpty())
                    val lot = view.report.lots.single()
                    assertEquals(destination, lot.account)
                    assertEquals(null, lot.basis)
                } else {
                    // A treatment priced in another currency keeps its lot with unknown basis, marked as a mismatch.
                    assertTrue(view.missingTreatments.isEmpty())
                    assertTrue(view.invalidTreatments.isEmpty())
                    assertEquals(listOf(ActivityId("source")), view.currencyMismatch)
                    val lot = view.report.lots.single()
                    assertEquals(destination, lot.account)
                    assertEquals(null, lot.basis)
                }
                assertTrue(view.report.disposals.isEmpty())
            }
        }
    }

    @Test fun destinationDiagnosticsExcludeUnrelatedAssetInSourceAccount() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            transfer(app, first, destination)
            val unrelated =
                movement("unrelated", first, "1").copy(
                    amount = AtomicAmount(AssetId("token:other"), ExactInteger.parse("1")),
                )
            app.transactions.saveManualActivity(activity("unrelated", 3, listOf(unrelated)))
            app.accounts.savePortfolio(Portfolio(selected, "Destination", "USD", accountIds = setOf(destination)))
            val view = app.accounting.report(selected)
            assertEquals(
                Rational.of("10"),
                view.report.lots
                    .single()
                    .basis,
            )
            assertTrue(view.missingTreatments.isEmpty())
            assertTrue(view.invalidTreatments.isEmpty())
        }
    }

    @Test fun sameAccountInternalTransferIsInvalidWithoutCreatingBasis() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            transfer(app, first, first)
            val view = app.accounting.report(selected)
            assertEquals(listOf(ActivityId("transfer")), view.invalidTreatments)
            assertTrue(view.report.lots.isEmpty())
            assertTrue(view.report.disposals.isEmpty())
        }
    }

    @Test fun unrelatedOwnerUnverifiedBitcoinDoesNotMakeSelectedBasisUnknown() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            ActivityRepository(db).save(activity("other", 2, listOf(movement("other", second, "1")), false, "bitcoin-v1"))
            app.reload()
            app.accounting.saveTreatments(ActivityId("other"), listOf(Treatment.Acquire(EventId("other"), quote("USD"))))
            val view = app.accounting.report(selected)
            assertEquals(
                Rational.of("10"),
                view.report.lots
                    .single()
                    .basis,
            )
            assertTrue(view.orderingUncertain.isEmpty())
            val all = app.accounting.report()
            assertEquals(
                Rational.of("10"),
                all.report.lots
                    .single { it.account == first }
                    .basis,
            )
            assertEquals(listOf(ActivityId("other")), all.orderingUncertain)
        }
    }

    @Test fun crossOwnerInternalTransferIsInvalidWithoutCreatingBasis() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            buy(app, "own", first, "USD")
            transfer(app, first, second)
            val view = app.accounting.report()
            assertEquals(listOf(ActivityId("transfer")), view.invalidTreatments)
            assertTrue(view.report.lots.isEmpty())
            assertTrue(view.report.disposals.isEmpty())
        }
    }

    private fun setup(db: SqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { 1000L }
        val owner = OwnerId("first-owner")
        val other = OwnerId("second-owner")
        app.accounts.saveOwner(Owner(owner, "First owner"))
        app.accounts.saveOwner(Owner(other, "Second owner"))
        app.accounts.saveAccount(Account(first, owner, "First", AccountKind.ACCOUNT))
        app.accounts.saveAccount(Account(destination, owner, "Destination", AccountKind.ACCOUNT))
        app.accounts.saveAccount(Account(second, other, "Second", AccountKind.ACCOUNT))
        app.accounts.savePortfolio(Portfolio(selected, "First", "USD", ownerIds = setOf(owner)))
        return app
    }

    private fun buy(
        app: PortfolioApplication,
        id: String,
        account: AccountId,
        currency: String?,
    ) {
        app.transactions.saveManualActivity(activity(id, 1, listOf(movement(id, account, "1"))))
        if (currency != null) app.accounting.saveTreatments(ActivityId(id), listOf(Treatment.Acquire(EventId(id), quote(currency))))
    }

    private fun transfer(
        app: PortfolioApplication,
        from: AccountId,
        to: AccountId,
    ) {
        app.transactions.saveManualActivity(activity("transfer", 2, listOf(movement("out", from, "-1"), movement("in", to, "1"))))
        app.accounting.saveTreatments(ActivityId("transfer"), listOf(Treatment.InternalTransfer(EventId("out"), EventId("in"))))
    }

    private fun quote(currency: String) = QuoteValue(AssetId(currency), Rational.of("10"))

    private fun movement(
        id: String,
        account: AccountId,
        units: String,
    ) = Movement(EventId(id), account, AtomicAmount(btc, ExactInteger.parse(units)), MovementRole.TRANSFER)

    private fun activity(
        id: String,
        at: Long,
        movements: List<Movement>,
        manual: Boolean = true,
        decoder: String? = null,
    ) = Activity(
        ActivityId(id),
        at,
        id,
        ActivityKind.OTHER,
        ActivityStatus.CONFIRMED,
        movements,
        if (manual) emptySet() else setOf(SourceRecordId("source:$id")),
        decoder,
        manual,
    )
}
