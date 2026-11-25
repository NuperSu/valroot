package io.valroot.core.bitcoin

import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.HistoryRequest
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.FeeAllocationReason
import io.valroot.core.ledger.LedgerDeltas
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ProviderId
import io.valroot.core.model.SourceId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class EsploraTest {
    private val address = "1A1zP1eP5QGefi2DMPTfTL5SLmv7DivfNa"
    private val account = AccountId("account")
    private val request = HistoryRequest(SourceId("source"), ProviderId("esplora"), BITCOIN_MAINNET, account)
    private val id = "a".repeat(64)

    private fun tx(confirmed: Boolean) =
        """{"txid":"$id","vin":[{"is_coinbase":false,"prevout":{"scriptpubkey_address":"$address","value":10000}}],"vout":[{"scriptpubkey_address":"$address","value":3000},{"scriptpubkey_address":"external","value":6000}],"fee":1000,"status":{"confirmed":$confirmed${if (confirmed) ",\"block_time\":123" else ""}}}"""

    @Test
    fun decodesOwnedChangeAndFeeFromPersistableObservation() {
        val fetcher =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path ->
                    if (path.endsWith("mempool")) "[]" else "[${tx(true)}]"
                },
                { "2026-01-01T00:00:00Z" },
            )
        val page = fetcher.fetch(request)
        assertEquals(Coverage.COMPLETE, page.coverage)
        val activity = BitcoinDecoder(mapOf(address to account)).decode(page.observations.single()).single()
        assertEquals(ActivityStatus.CONFIRMED, activity.status)
        assertEquals(
            "-7000",
            LedgerDeltas
                .calculate(listOf(activity))
                .getValue(account)
                .getValue(BITCOIN_ASSET)
                .toString(),
        )
        assertEquals(
            "-1000",
            activity.movements
                .single { it.role == MovementRole.FEE }
                .amount.atomicUnits
                .toString(),
        )
    }

    @Test
    fun pendingAndConfirmationShareIdentity() {
        fun observation(confirmed: Boolean) =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path ->
                    if (path.endsWith("mempool") == !confirmed) "[${tx(confirmed)}]" else "[]"
                },
                { "2026-11-06T10:00:00Z" },
            ).fetch(request).observations.single()
        val decoder = BitcoinDecoder(mapOf(address to account))
        val pending = decoder.decode(observation(false)).single()
        val confirmed = decoder.decode(observation(true)).single()
        assertEquals(pending.id, confirmed.id)
        assertEquals(ActivityStatus.PENDING, pending.status)
        assertEquals(ActivityStatus.CONFIRMED, confirmed.status)
        // Pending transactions have no block time; they are dated by retrieval, never at the epoch.
        assertEquals(1793959200000L, pending.occurredAtEpochMillis)
        assertEquals(emptyMap(), LedgerDeltas.calculate(listOf(pending)))
    }

    @Test
    fun paginatesConfirmedHistoryAndTreatsTheMempoolLimitAsComplete() {
        val chain = (0 until 25).joinToString(",") { tx(true).replace(id, it.toString(16).padStart(64, '0')) }
        val pending = (25 until 75).joinToString(",") { tx(false).replace(id, it.toString(16).padStart(64, '0')) }
        val fetcher =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path ->
                    when {
                        path.endsWith("mempool") -> "[$pending]"
                        path.endsWith("/chain") -> "[$chain]"
                        else -> "[]"
                    }
                },
                { "2026-01-01T00:00:00Z" },
            )
        val first = fetcher.fetch(request)
        assertEquals(75, first.observations.size)
        val second = fetcher.fetch(request.copy(cursor = first.nextCursor))
        assertEquals(null, second.nextCursor)
        // Confirmed history is complete; the scan records separately that only 50 pending transactions were listed.
        assertEquals(Coverage.COMPLETE, second.coverage)
    }

    @Test
    fun aTransactionThatConfirmsBetweenRequestsIsKeptOnceAsConfirmed() {
        val fetcher =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path -> if (path.endsWith("mempool")) "[${tx(false)}]" else "[${tx(true)}]" },
                { "2026-01-01T00:00:00Z" },
            )
        val observation = fetcher.fetch(request).observations.single()
        assertEquals(ActivityStatus.CONFIRMED, BitcoinDecoder(mapOf(address to account)).decode(observation).single().status)
    }

    @Test
    fun aDataOutputDoesNotTurnASelfTransferIntoAPayment() {
        val change = "1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2"
        val payload =
            """{"txid":"$id","vin":[{"is_coinbase":false,"prevout":{"scriptpubkey_address":"$address","value":10000}}],""" +
                """"vout":[{"scriptpubkey_address":"$change","value":9000},{"scriptpubkey_type":"op_return","value":0}],""" +
                """"fee":1000,"status":{"confirmed":true,"block_time":123}}"""
        val observation =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path -> if (path.endsWith("mempool")) "[]" else "[$payload]" },
                { "2026-01-01T00:00:00Z" },
            ).fetch(request).observations.single()
        val activity = BitcoinDecoder(mapOf(address to account, change to account)).decode(observation).single()
        assertEquals(io.valroot.core.ledger.ActivityKind.TRANSFER, activity.kind)
    }

    @Test
    fun resolvesBlockPositionAndRejectsMissingTransactions() {
        val hash = "b".repeat(64)
        val payload = tx(true).replace("\"block_time\":123", "\"block_time\":123,\"block_height\":42,\"block_hash\":\"$hash\"")
        val fetcher =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path ->
                    if (path.endsWith("mempool")) "[]" else "[$payload]"
                },
                { "2026-01-01T00:00:00Z" },
            )
        val observation = fetcher.fetch(request).observations.single()
        val resolved = BitcoinBlockOrdering.resolve(listOf(observation), EsploraTransport { "[\"${"0".repeat(64)}\",\"$id\"]" })
        assertEquals("bitcoin-block:$hash", resolved.blocks.single().id)
        val activity = BitcoinDecoder(mapOf(address to account)).decode(resolved.transactions.single()).single()
        assertEquals("bitcoin-chain:00000000000000000042:0000000001:$id", activity.orderingKey)
        assertEquals(setOf("bitcoin:$id", "bitcoin-block:$hash"), activity.sources.map { it.value }.toSet())
        assertFails { BitcoinBlockOrdering.resolve(listOf(observation), EsploraTransport { "[]" }) }
    }

    @Test
    fun validatesSegwitAddressesAgainstBip350Vectors() {
        val valid =
            listOf(
                "BC1QW508D6QEJXTDG4Y5R3ZARVARY0C5XW7KV8F3T4",
                "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqzk5jj0",
            )
        valid.forEach { assertEquals(it.lowercase(), bitcoinMainnetAddress(it)) }
        listOf(
            "bc1p0xlxvlhemja6c4dqv22uapctqupfhlxm9h8z3k2e72q4k9hcz7vqh2y7hd",
            "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kemeawh",
            "bc1pw5dgrnzv",
            "BC1QR508D6QEJXTDG4Y5R3ZARVARYV98GJ9P",
            // A valid BIP-350 encoding of witness version 16, which no wallet uses; only versions 0 and 1 are accepted.
            "BC1SW50QGDZ25J",
        ).forEach { assertFails { bitcoinMainnetAddress(it) } }
    }

    @Test
    fun rejectsInvalidTransactionAmounts() {
        val invalid =
            listOf(
                tx(true).replace("\"fee\":1000", "\"fee\":999"),
                tx(true).replace("\"value\":10000", "\"value\":2100000000000001"),
                tx(true).replace("\"vin\":[{", "\"vin\":[],\"ignored\":[{"),
            )
        invalid.forEach { content ->
            val fetcher =
                EsploraHistoryFetcher(
                    mapOf(account to address),
                    EsploraTransport { path ->
                        if (path.endsWith("mempool")) "[]" else "[$content]"
                    },
                    { "2026-01-01T00:00:00Z" },
                )
            assertFails { fetcher.fetch(request) }
        }
    }

    @Test
    fun transferBetweenTrackedAccountsKeepsEachNetDelta() {
        val otherAddress = "1BitcoinEaterAddressDontSendf59kuE"
        val other = AccountId("other")
        val payload = tx(true).replace("\"external\"", "\"$otherAddress\"")
        val fetcher =
            EsploraHistoryFetcher(
                mapOf(account to address),
                EsploraTransport { path ->
                    if (path.endsWith("mempool")) "[]" else "[$payload]"
                },
                { "2026-01-01T00:00:00Z" },
            )
        val activity =
            BitcoinDecoder(
                mapOf(address to account, otherAddress to other),
            ).decode(fetcher.fetch(request).observations.single()).single()
        val balances = LedgerDeltas.calculate(listOf(activity))
        assertEquals("-7000", balances.getValue(account).getValue(BITCOIN_ASSET).toString())
        assertEquals("6000", balances.getValue(other).getValue(BITCOIN_ASSET).toString())
    }

    @Test
    fun feeFromSeveralPayersIsRecordedWithoutChangingBalances() {
        val otherAddress = "1BitcoinEaterAddressDontSendf59kuE"
        val other = AccountId("other")
        val twoTracked =
            """{"txid":"$id","vin":[{"is_coinbase":false,"prevout":{"scriptpubkey_address":"$address","value":10000}},{"is_coinbase":false,"prevout":{"scriptpubkey_address":"$otherAddress","value":5000}}],"vout":[{"scriptpubkey_address":"external","value":14000}],"fee":1000,"status":{"confirmed":true,"block_time":123}}"""
        val mixed = twoTracked.replace("\"$otherAddress\"", "\"external\"")
        val owners = mapOf(address to account, otherAddress to other)

        fun decode(payload: String) =
            BitcoinDecoder(owners)
                .decode(
                    EsploraHistoryFetcher(
                        mapOf(account to address),
                        EsploraTransport { path -> if (path.endsWith("mempool")) "[]" else "[$payload]" },
                        { "2026-01-01T00:00:00Z" },
                    ).fetch(request).observations.single(),
                ).single()
        val shared = decode(twoTracked)
        assertEquals(emptyList(), shared.movements.filter { it.role == MovementRole.FEE })
        val fee = shared.unallocatedFees.single()
        assertEquals(FeeAllocationReason.MULTIPLE_TRACKED_PAYERS, fee.reason)
        assertEquals(setOf(account, other), fee.candidateAccounts)
        assertEquals("1000", fee.amount.atomicUnits.toString())
        val balances = LedgerDeltas.calculate(listOf(shared))
        assertEquals("-10000", balances.getValue(account).getValue(BITCOIN_ASSET).toString())
        assertEquals("-5000", balances.getValue(other).getValue(BITCOIN_ASSET).toString())
        val partial = decode(mixed).unallocatedFees.single()
        assertEquals(FeeAllocationReason.MIXED_TRACKED_EXTERNAL_PAYERS, partial.reason)
        assertEquals(setOf(account), partial.candidateAccounts)
    }

    @Test
    fun rejectsInvalidAddressesAndMalformedPages() {
        assertFails { bitcoinMainnetAddress(address.dropLast(1) + "b") }
        assertFails { bitcoinMainnetAddress("mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn") }
        val fetcher = EsploraHistoryFetcher(mapOf(account to address), EsploraTransport { "[{}]" }, { "now" })
        assertFails { fetcher.fetch(request) }
    }
}
