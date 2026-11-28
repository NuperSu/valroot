package io.valroot.core.futures.imports

import io.valroot.core.exchange.imports.DetectedTable
import io.valroot.core.exchange.imports.EvidenceRole
import io.valroot.core.exchange.imports.ExportReports
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportRepository
import io.valroot.core.exchange.imports.ImportStatus
import io.valroot.core.exchange.imports.ImportedRecord
import io.valroot.core.exchange.imports.RecordKind
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesRepository
import io.valroot.core.futures.FuturesSource
import io.valroot.core.model.AccountId

/** Futures rows of earlier imports: how many were read into futures records, and how many still cannot be. */
data class DeferredFutures(
    val read: Int,
    val waiting: Int,
)

/** Futures rows of an import batch: read in the preview, saved with the batch, and read again from saved rows. */
internal object FuturesImportBatch {
    /** Whether [record] is a futures row (a deferred row), which the import keeps apart from the account's history. */
    fun deferred(record: ImportedRecord) = record.role == EvidenceRole.DEFERRED || record.kind == RecordKind.DERIVATIVE

    /** The futures records of the futures rows among [records] of [table], by source row number. */
    fun read(
        table: DetectedTable,
        records: List<ImportedRecord>,
        offset: ImportOffset?,
    ): Map<Int, List<FuturesRecord>> {
        if (!FuturesImports.reads(table.report.id)) return emptyMap()
        val rows = records.filter(::deferred).sortedBy { it.source.row }
        val read = FuturesImports.read(table.report, rows.map { it.cells }, offset, table.table.file, table.table.date1904)
        return rows.map { it.source.row }.zip(read).toMap()
    }

    /** [records] with each undated futures row dated by its futures records, so previews show the period they cover. */
    fun dated(
        records: List<ImportedRecord>,
        futures: Map<Int, List<FuturesRecord>>,
    ): List<ImportedRecord> =
        records.map { record ->
            val at = futures[record.source.row]?.minOfOrNull { it.atMillis }
            if (deferred(record) && record.atMillis == 0L && at != null) record.copy(atMillis = at) else record
        }

    /** Saves a committed batch's futures records with the period each report covers per account. */
    fun save(
        repository: FuturesRepository,
        batch: String,
        records: List<Triple<AccountId, String, List<FuturesRecord>>>,
    ) {
        val source = FuturesSource.file(batch)
        records.forEach { (account, _, list) -> repository.save(account, source, list) }
        records.groupBy { it.first to it.second }.forEach { (accountReport, list) ->
            val all = list.flatMap { it.third }
            if (all.isEmpty()) return@forEach
            val label = ExportReports.all.firstOrNull { it.id == accountReport.second }?.label ?: accountReport.second
            repository.saveCoverage(
                accountReport.first,
                FuturesCoverage(
                    accountReport.second,
                    source,
                    all.minOf { it.atMillis },
                    all.maxOf { it.atMillis },
                    FuturesCoverageState.COMPLETE,
                    "${all.first().venue.label} $label",
                ),
            )
        }
    }

    /**
     * Reads the futures rows of earlier imports again, a file's rows of one report together in file order, and keeps
     * those that give records ([save]); rows that still cannot be read (no time zone, a report without a reader) stay
     * deferred. Only rows of [accounts] count, when given; a file's other rows are still read with them, so each row is
     * numbered as when the file was imported. When saving, each batch's records are replaced by what its rows give now;
     * deferred rows that give records are added only when [addDeferred].
     */
    fun reread(
        imports: ImportRepository,
        futures: FuturesRepository,
        accounts: Collection<AccountId>?,
        save: Boolean,
        addDeferred: Boolean = true,
    ): DeferredFutures {
        var read = 0
        var waiting = 0
        val byBatch = mutableMapOf<String, MutableList<Triple<AccountId, String, List<FuturesRecord>>>>()
        imports
            .futuresSources()
            .groupBy { listOf(it.batch, it.fileHash, it.member, it.sheet, it.report) }
            .values
            .forEach { group ->
                val ordered = group.sortedWith(compareBy({ it.row }, { it.seq }))
                val first = ordered.first()
                val results =
                    ExportReports.all.firstOrNull { it.id == first.report }?.let { report ->
                        FuturesImports.read(
                            report,
                            ordered.map { it.cells },
                            first.offsetMinutes?.let(::ImportOffset),
                            first.fileName,
                            first.date1904,
                        )
                    } ?: ordered.map { emptyList() }
                val saved = byBatch.getOrPut(first.batch) { mutableListOf() }
                ordered.zip(results).forEach { (row, records) ->
                    val account = row.account
                    if (accounts != null && account !in accounts) return@forEach
                    when {
                        account == null || records.isEmpty() -> if (row.status == ImportStatus.DEFERRED) waiting++
                        row.status == ImportStatus.FUTURES -> saved += Triple(account, row.report, records)
                        else -> {
                            read++
                            if (save && !addDeferred) return@forEach
                            saved += Triple(account, row.report, records)
                            if (save) imports.setStatus(row.batch, row.seq, ImportStatus.FUTURES)
                        }
                    }
                }
            }
        if (save) {
            // Every futures row of a batch was read again: what the batch saved before, under keys an earlier reading
            // gave, is replaced by what its rows give now. Other sources' evidence stays.
            byBatch.forEach { (batch, records) ->
                futures.forgetEvidence(FuturesSource.file(batch))
                if (records.isNotEmpty()) save(futures, batch, records)
            }
        }
        return DeferredFutures(read, waiting)
    }
}
