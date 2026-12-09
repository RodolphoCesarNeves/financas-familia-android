package com.rodolpho.despesasfamilia

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.UUID
import java.text.Normalizer
import java.time.LocalDate
import java.time.format.DateTimeFormatter

data class Expense(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    /** Amount due in this month, stored as whole cents. */
    val amount: Long,
    val kind: String,
    val payer: String,
    val debtor: String,
    val category: String,
    val installmentAmount: Long,
    val remaining: Int,
    val totalAmount: Long = amount,
    val installmentNumber: Int = 1,
    val totalInstallments: Int = remaining,
    val isPaid: Boolean = false,
    val isArrears: Boolean = false,
    val purchaseDate: String = LocalDate.now().toString(),
    val seriesId: String = id,
    val isRecurring: Boolean = false
)

data class DebtTotals(
    val annyOwes: Long = 0,
    val rodolphoOwes: Long = 0,
    val thirdPartiesOwe: Map<String, Long> = emptyMap()
) {
    val settlementDifference: Long get() = rodolphoOwes - annyOwes
    val settlementAmount: Long get() = kotlin.math.abs(settlementDifference)
    val settlementPayer: String? get() = when {
        settlementDifference > 0 -> "Rodolpho"
        settlementDifference < 0 -> "Anny"
        else -> null
    }
    val settlementReceiver: String? get() = when {
        settlementDifference > 0 -> "Anny"
        settlementDifference < 0 -> "Rodolpho"
        else -> null
    }
}

data class PaymentTransition(
    val updatedCurrentMonthExpenses: List<Expense>,
    val nextMonthInstallment: Expense?
)

data class BulkPaymentTransition(val updatedExpenses: List<Expense>, val nextMonthInstallments: List<Expense>)

data class ExpenseConflict(
    val monthKey: String,
    val appExpense: Expense,
    val fileExpense: Expense,
    val appExists: Boolean = true,
    val fileExists: Boolean = true
) {
    val key: String get() = "$monthKey|${appExpense.id}"
}

enum class BackupConflictChoice { APP, FILE }

data class BackupMergeResult(val months: Map<String, List<Expense>>, val conflicts: List<ExpenseConflict>)

data class MonthlySpending(val monthKey: String, val totalCents: Long, val categoryTotals: List<Pair<String, Long>>)

data class PaymentSummary(
    val paidCents: Long,
    val openCents: Long,
    val paidCount: Int,
    val openCount: Int
) {
    val totalCents: Long get() = paidCents + openCents
    val totalCount: Int get() = paidCount + openCount
}

data class ExpenseGroup(val title: String, val expenses: List<Expense>) {
    val totalCents: Long get() = expenses.sumOf { it.amount.coerceAtLeast(0) }
}

data class ReportRow(
    val expenseId: String,
    val purchaseDate: String,
    val description: String,
    val detail: String,
    val category: String,
    val payer: String,
    val installmentLabel: String,
    val amountCents: Long,
    val status: String
)

object FinanceMath {
    const val CURRENT_BACKUP_SCHEMA = 2

    /** Accepts only generated monthly PDF names, including the active user-filter suffix. */
    fun isValidReportFileName(name: String): Boolean =
        Regex("^relatorio-despesas-\\d{4}-(0[1-9]|1[0-2])-[a-z0-9]+(?:-[a-z0-9]+)*\\.pdf$").matches(name)

    /** Stable filter options; removes blank names and case-insensitive duplicates. */
    fun userFilterOptions(additionalUsers: Iterable<String>): List<String> {
        val seen = mutableSetOf<String>()
        return (listOf("Todos", "Anny", "Rodolpho") + additionalUsers.map(String::trim))
            .filter(String::isNotBlank)
            .filter { seen.add(it.lowercase(Locale.ROOT)) }
    }

    /** Presentation-only projection. Matches the selected payer or debtor. */
    fun filterExpensesByUser(expenses: List<Expense>, user: String?): List<Expense> {
        val selected = user?.trim().orEmpty()
        if (selected.isBlank() || selected.equals("Todos", ignoreCase = true)) return expenses.toList()
        return expenses.filter { expense ->
            expense.payer.trim().equals(selected, ignoreCase = true) ||
                expense.debtor.trim().equals(selected, ignoreCase = true)
        }
    }

    /** Missing version means a legacy backup; reject invalid and newer unknown schemas. */
    fun isSupportedBackupSchema(version: Int?): Boolean =
        version == null || version in 1..CURRENT_BACKUP_SCHEMA

    /** Reject arbitrary JSON documents before treating them as an empty backup. */
    fun hasRecognizedBackupKeys(keys: Set<String>): Boolean {
        val monthKey = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
        return "schemaVersion" in keys || "extra_users" in keys ||
            "expense_categories" in keys || keys.any(monthKey::matches)
    }

    private val brlWithComma = Regex("^(?:[0-9]+|[0-9]{1,3}(?:\\.[0-9]{3})+)(?:,[0-9]{1,2})?$")
    private val decimalOrWhole = Regex("^[0-9]+(?:\\.[0-9]{1,2})?$")
    private val groupedThousands = Regex("^[0-9]{1,3}(?:\\.[0-9]{3})+$")

    fun parseMoneyToCents(text: String): Long? {
        val raw = text.trim().replace("R$", "", ignoreCase = true).replace(" ", "")
        if (raw.isEmpty()) return null

        val normalized = when {
            raw.contains(',') -> {
                if (!brlWithComma.matches(raw)) return null
                raw.replace(".", "").replace(',', '.')
            }
            decimalOrWhole.matches(raw) -> raw
            groupedThousands.matches(raw) -> raw.replace(".", "")
            else -> return null
        }

        return try {
            BigDecimal(normalized).multiply(BigDecimal(100))
                .setScale(0, RoundingMode.HALF_UP).longValueExact()
        } catch (_: Exception) {
            null
        }
    }

    /** Split a total into cent-accurate installments; leftover cents go to earliest installments. */
    fun installmentAmount(totalCents: Long, installmentCount: Int, installmentNumber: Int): Long {
        require(totalCents >= 0) { "Total não pode ser negativo" }
        require(installmentCount > 0) { "A quantidade de parcelas deve ser positiva" }
        require(installmentNumber in 1..installmentCount) { "Parcela fora do intervalo" }
        val base = totalCents / installmentCount
        val remainder = totalCents % installmentCount
        return base + if (installmentNumber <= remainder) 1 else 0
    }

    fun nextInstallment(current: Expense): Expense? {
        if (current.remaining <= 1) return null
        val nextNumber = current.installmentNumber + 1
        if (nextNumber > current.totalInstallments) return null
        val nextAmount = installmentAmount(current.totalAmount, current.totalInstallments, nextNumber)
        return current.copy(
            id = UUID.randomUUID().toString(), amount = nextAmount,
            installmentAmount = nextAmount, remaining = current.remaining - 1,
            installmentNumber = nextNumber, isPaid = false
        )
    }

    /** Creates one monthly copy for each active recurring expense, without duplicating existing series. */
    fun generateRecurringExpenses(sourceMonth: List<Expense>, targetMonth: List<Expense>, targetDate: LocalDate): List<Expense> {
        val existingSeries = targetMonth.filter { it.isRecurring }.map { it.seriesId }.toSet()
        val additions = sourceMonth.filter { it.isRecurring && !it.isArrears && it.seriesId !in existingSeries }
            .map { source ->
                source.copy(
                    id = UUID.randomUUID().toString(), amount = source.amount,
                    installmentAmount = source.amount, remaining = 1, totalAmount = source.amount,
                    installmentNumber = 1, totalInstallments = 1, isPaid = false, isArrears = false,
                    purchaseDate = targetDate.withDayOfMonth(1).toString()
                )
            }
        return targetMonth + additions
    }

    /** Applies recurring edits from the selected month forward, leaving all earlier history untouched. */
    fun updateRecurringFuture(
        months: Map<String, List<Expense>>, seriesId: String, fromMonth: String,
        updated: Expense, enabled: Boolean
    ): Map<String, List<Expense>> {
        val result = months.toMutableMap()
        months.keys.filter { it >= fromMonth }.forEach { monthKey ->
            val rows = months.getValue(monthKey)
            val matching = rows.filter { it.seriesId == seriesId }
            if (matching.isEmpty()) return@forEach
            val rewritten = rows.mapNotNull { row ->
                if (row.seriesId != seriesId) row
                else if (!enabled && row.id != updated.id) null
                else if (!enabled) updated.copy(isRecurring = false)
                else row.copy(
                    title = updated.title, amount = updated.amount, installmentAmount = updated.amount,
                    totalAmount = updated.amount, kind = updated.kind, payer = updated.payer,
                    debtor = updated.debtor, category = updated.category, isRecurring = true
                )
            }
            result[monthKey] = rewritten
        }
        if (!enabled) {
            months.keys.filter { it < fromMonth }.forEach { monthKey ->
                result[monthKey] = months.getValue(monthKey).map { row ->
                    if (row.seriesId == seriesId) row.copy(isRecurring = false) else row
                }
            }
        }
        return result
    }

    /** Stops a recurring series from the selected month onward, preserving earlier expense rows. */
    fun deleteRecurringFuture(
        months: Map<String, List<Expense>>, seriesId: String, fromMonth: String
    ): Map<String, List<Expense>> = months.mapValues { (monthKey, rows) ->
        if (monthKey < fromMonth) rows.map { row ->
            if (row.seriesId == seriesId) row.copy(isRecurring = false) else row
        } else rows.filterNot { it.seriesId == seriesId }
    }

    /** Marks all visible unpaid rows as paid and prepares the next installment for each series. */
    fun markAllPaid(expenses: List<Expense>): BulkPaymentTransition {
        val updated = expenses.map { if (it.isPaid) it else it.copy(isPaid = true) }
        val next = expenses.filterNot { it.isPaid }.mapNotNull(::nextInstallment)
        return BulkPaymentTransition(updated, next)
    }

    /** Updates an open installment and later unpaid installments while preserving paid history. */
    fun editInstallmentSeries(
        expenses: List<Expense>, editingId: String, title: String, totalCents: Long, installmentCount: Int
    ): List<Expense>? {
        if (title.isBlank() || totalCents <= 0 || installmentCount !in 1..120) return null
        val editing = expenses.firstOrNull { it.id == editingId } ?: return null
        if (installmentCount < editing.installmentNumber) return null
        return expenses.mapNotNull { expense ->
            val belongsToFutureSeries = expense.seriesId == editing.seriesId && !expense.isPaid &&
                expense.installmentNumber >= editing.installmentNumber
            val shouldEditPaidRow = expense.id == editingId && expense.isPaid
            if (!belongsToFutureSeries && !shouldEditPaidRow) return@mapNotNull expense
            if (expense.installmentNumber > installmentCount) return@mapNotNull null
            val amount = installmentAmount(totalCents, installmentCount, expense.installmentNumber)
            expense.copy(
                title = title.trim(), amount = amount, installmentAmount = amount,
                totalAmount = totalCents, totalInstallments = installmentCount,
                remaining = (installmentCount - expense.installmentNumber + 1).coerceAtLeast(0)
            )
        }
    }

    /** A repeated description in the same month becomes an explicitly numbered purchase. */
    fun duplicateSafeTitle(title: String, existingTitles: Iterable<String>): String {
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return trimmed
        val suffix = Regex("\\s+\\d+⁰\\s+compra$", RegexOption.IGNORE_CASE)
        val base = suffix.replace(trimmed, "").trim().ifBlank { trimmed }
        fun normalized(value: String) = value.trim().lowercase(Locale.ROOT)
            .let { suffix.replace(it, "").trim() }
        val priorTitles = existingTitles.filter { normalized(it) == normalized(base) }.toList()
        val prior = priorTitles.size
        val canonicalBase = priorTitles.firstOrNull()?.let { suffix.replace(it.trim(), "").trim() } ?: base
        return if (prior == 0) trimmed else "$canonicalBase ${prior + 1}⁰ compra"
    }

    fun formatPurchaseDate(isoDate: String): String = runCatching {
        LocalDate.parse(isoDate).format(DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale("pt", "BR")))
    }.getOrDefault(isoDate)

    /** Adds missing rows from both copies; same-ID edits are returned for an explicit choice. */
    fun mergeBackupMonths(
        appMonths: Map<String, List<Expense>>,
        fileMonths: Map<String, List<Expense>>,
        choices: Map<String, BackupConflictChoice> = emptyMap()
    ): BackupMergeResult {
        val conflicts = mutableListOf<ExpenseConflict>()
        val merged = linkedMapOf<String, List<Expense>>()
        (appMonths.keys + fileMonths.keys).distinct().forEach { month ->
            val appRows = appMonths[month].orEmpty()
            val fileRows = fileMonths[month].orEmpty()
            val appById = appRows.associateBy { it.id }
            val fileById = fileRows.associateBy { it.id }
            val result = linkedMapOf<String, Expense>()
            appRows.forEach { result[it.id] = it }
            appRows.forEach { local ->
                val remote = fileById[local.id]
                if (remote == null) {
                    val conflict = ExpenseConflict(month, local, local, appExists = true, fileExists = false)
                    conflicts.add(conflict)
                    when (choices[conflict.key]) {
                        BackupConflictChoice.APP, null -> result[local.id] = local
                        BackupConflictChoice.FILE -> result.remove(local.id)
                    }
                }
            }
            fileRows.forEach { remote ->
                val local = appById[remote.id]
                if (local == null) {
                    val conflict = ExpenseConflict(month, remote, remote, appExists = false, fileExists = true)
                    conflicts.add(conflict)
                    when (choices[conflict.key]) {
                        BackupConflictChoice.APP -> result.remove(remote.id)
                        BackupConflictChoice.FILE, null -> result[remote.id] = remote
                    }
                } else if (local != remote) {
                    val conflict = ExpenseConflict(month, local, remote)
                    conflicts.add(conflict)
                    when (choices[conflict.key]) {
                        BackupConflictChoice.APP -> result[local.id] = local
                        BackupConflictChoice.FILE -> result[remote.id] = remote
                        null -> Unit
                    }
                }
            }
            merged[month] = result.values.toList()
        }
        return BackupMergeResult(merged, conflicts)
    }

    /** Creates display-ready rows for the PDF expense table. */
    fun reportRows(expenses: List<Expense>): List<ReportRow> =
        expenses.sortedWith(compareBy<Expense> { it.purchaseDate }.thenBy { it.title.lowercase(Locale.ROOT) })
            .map { expense ->
                val detail = when (expense.kind) {
                    "Terceiro" -> "Devedor: ${expense.debtor.ifBlank { "Não informado" }}"
                    "Exclusiva" -> "Exclusiva: ${expense.debtor.ifBlank { "Não informado" }}"
                    else -> expense.kind
                }
                ReportRow(
                    expenseId = expense.id,
                    purchaseDate = formatPurchaseDate(expense.purchaseDate),
                    description = expense.title,
                    detail = detail,
                    category = expense.category.ifBlank { "Sem categoria" },
                    payer = expense.payer,
                    installmentLabel = if (expense.totalInstallments > 1) "Parc. ${expense.installmentNumber}/${expense.totalInstallments}" else "À vista",
                    amountCents = expense.amount,
                    status = when {
                        expense.isPaid -> "PAGO"
                        expense.isArrears -> "ATRASO"
                        else -> "ABERTO"
                    }
                )
            }

    fun reportLines(expenses: List<Expense>): List<String> = buildList {
        add("RELATÓRIO DE DESPESAS")
        add("Registros: ${expenses.size}")
        add("Total lançado: ${expenses.sumOf { it.amount.coerceAtLeast(0) }}")
        add("Total pago: ${expenses.filter { it.isPaid }.sumOf { it.amount.coerceAtLeast(0) }}")
        add("Total em aberto: ${expenses.filterNot { it.isPaid }.sumOf { it.amount.coerceAtLeast(0) }}")
        expenses.forEach { expense ->
            val status = if (expense.isPaid) "PAGO" else "EM ABERTO"
            val parts = if (expense.totalInstallments > 1) " · ${expense.installmentNumber}/${expense.totalInstallments}" else ""
            add("${expense.title} · ${formatPurchaseDate(expense.purchaseDate)}$parts · $status")
        }
    }

    fun markExpenseUnpaid(expenses: List<Expense>, expenseId: String): List<Expense>? {
        val rows = expenses.toMutableList()
        val index = rows.indexOfFirst { it.id == expenseId }
        if (index < 0 || !rows[index].isPaid) return null
        rows[index] = rows[index].copy(isPaid = false)
        return rows
    }

    fun markExpensePaid(expenses: List<Expense>, expenseId: String): PaymentTransition? {
        val rows = expenses.toMutableList()
        val index = rows.indexOfFirst { it.id == expenseId }
        if (index < 0 || rows[index].isPaid) return null
        val current = rows[index]
        rows[index] = current.copy(isPaid = true)
        return PaymentTransition(rows, nextInstallment(current))
    }

    fun carryForwardUnpaid(sourceMonth: List<Expense>, nextMonth: List<Expense>): List<Expense> {
        val result = nextMonth.toMutableList()
        sourceMonth.filter { !it.isPaid }.forEach { unpaid ->
            val arrears = unpaid.copy(isPaid = false, isArrears = true)
            val existingIndex = result.indexOfFirst { it.id == unpaid.id }
            when {
                existingIndex < 0 -> result.add(arrears)
                !result[existingIndex].isPaid && result[existingIndex].isArrears && result[existingIndex] != arrears -> result[existingIndex] = arrears
            }
        }
        return result
    }

    fun removeUnpaidArrears(expenses: List<Expense>, expenseId: String): List<Expense> =
        expenses.filterNot { it.id == expenseId && it.isArrears && !it.isPaid }

    fun categoryIcon(category: String, kind: String = "", title: String = ""): String {
        val source = category.ifBlank { title }
        val normalized = Normalizer.normalize(source.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        return when {
            listOf("bebid", "drink", "cerveja", "vinho", "refrigerante", "bar").any(normalized::contains) -> "🍷"
            listOf("aliment", "comida", "refei", "food", "restaur", "mercado", "pizza", "lanch", "jantar", "almoco").any(normalized::contains) -> "🍽️"
            listOf("gasolina", "combust", "transporte", "uber", "carro", "pedagio").any(normalized::contains) -> "🚗"
            listOf("energia", "eletric", "luz", "tomada").any(normalized::contains) -> "⚡"
            listOf("festa", "show", "evento", "anivers").any(normalized::contains) -> "🎉"
            listOf("aluguel", "hosped", "hotel", "pousada", "casa", "moradia").any(normalized::contains) -> "🏠"
            listOf("educ", "escola", "curso", "material escolar").any(normalized::contains) -> "🎓"
            listOf("saude", "medic", "consulta", "farmacia").any(normalized::contains) -> "🩺"
            listOf("internet", "telefone", "celular").any(normalized::contains) -> "📶"
            kind == "Filho" -> "🧒"
            kind == "Exclusiva" -> "👤"
            kind == "Terceiro" -> "🤝"
            else -> "🛒"
        }
    }

    /** Groups the supplied (already filtered) expenses by payer, or debtor for third-party rows. */
    fun groupExpensesByUser(expenses: List<Expense>, sortOrder: String? = null): List<ExpenseGroup> {
        val grouped = linkedMapOf<String, Pair<String, MutableList<Expense>>>()
        expenses.forEach { expense ->
            val title = if (expense.kind == "Terceiro") {
                "Devedor: ${expense.debtor.trim().ifBlank { "Não informado" }}"
            } else {
                "Pago por: ${expense.payer.trim().ifBlank { "Não informado" }}"
            }
            val key = title.lowercase(Locale.ROOT)
            val entry = grouped.getOrPut(key) { title to mutableListOf() }
            entry.second.add(expense)
        }
        return grouped.values.map { (title, rows) ->
            ExpenseGroup(title, if (sortOrder == null || sortOrder == "Ordem padrão") rows.sortedWith(compareBy<Expense> { it.purchaseDate }.thenBy { it.title.lowercase(Locale.ROOT) }) else sortExpenses(rows, sortOrder))
        }.sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    /** Builds a chronological monthly series, preserving empty months and applying the same user filter. */
    fun monthlySpendingTrend(
        months: List<Pair<String, List<Expense>>>,
        selectedUserFilter: String?
    ): List<MonthlySpending> = months.map { (monthKey, rows) ->
        val filtered = filterExpensesByUser(rows, selectedUserFilter)
        MonthlySpending(
            monthKey = monthKey,
            totalCents = filtered.sumOf { it.amount.coerceAtLeast(0) },
            categoryTotals = categoryTotals(filtered)
        )
    }

    /** Exports the supplied (already filtered) month as spreadsheet-friendly UTF-8 CSV. */
    fun expensesCsv(monthKey: String, expenses: List<Expense>): String {
        require(Regex("^\\d{4}-(0[1-9]|1[0-2])$").matches(monthKey)) { "Mês inválido" }
        fun cell(value: String): String {
            // Spreadsheet applications may ignore leading whitespace/control characters
            // before formula markers; inspect the first meaningful character, not index 0.
            val firstMeaningful = value.firstOrNull { !it.isWhitespace() && !it.isISOControl() }
            val safe = if (firstMeaningful in listOf('=', '+', '-', '@')) "'$value" else value
            return "\"" + safe.replace("\"", "\"\"") + "\""
        }
        fun money(cents: Long): String = BigDecimal.valueOf(cents, 2).toPlainString().replace('.', ',')
        val rows = mutableListOf(listOf("Mês", "Data da compra", "Descrição", "Tipo", "Categoria", "Pagador", "Devedor", "Valor (R$)", "Parcela", "Situação", "Atraso", "Recorrente").joinToString(";") { cell(it) })
        expenses.forEach { expense ->
            val installment = if (expense.totalInstallments > 1) "${expense.installmentNumber}/${expense.totalInstallments}" else "À vista"
            rows += listOf(monthKey, expense.purchaseDate, expense.title, expense.kind, expense.category, expense.payer, expense.debtor, money(expense.amount), installment, if (expense.isPaid) "Paga" else "Em aberto", if (expense.isArrears) "Sim" else "Não", if (expense.isRecurring) "Sim" else "Não").joinToString(";") { cell(it) }
        }
        return "\uFEFF" + rows.joinToString("\r\n", postfix = "\r\n")
    }
    /** Groups monthly expense amounts by category, merging names case-insensitively. */
    fun categoryTotals(expenses: Iterable<Expense>): List<Pair<String, Long>> {
        val totals = linkedMapOf<String, Pair<String, Long>>()
        expenses.forEach { expense ->
            val name = expense.category.trim().ifBlank { "Sem categoria" }
            val key = name.lowercase(Locale.ROOT)
            val previous = totals[key]
            totals[key] = (previous?.first ?: name) to ((previous?.second ?: 0L) + expense.amount.coerceAtLeast(0))
        }
        return totals.values.sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first.lowercase(Locale.ROOT) })
    }

    /** Filters the visible list by text without changing stored expenses or financial totals. */
    fun searchExpenses(expenses: List<Expense>, query: String?): List<Expense> {
        val raw = query?.trim().orEmpty()
        if (raw.isBlank()) return expenses.toList()
        fun normalize(value: String): String = Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        val terms = normalize(raw).split(Regex("\\s+")).filter(String::isNotBlank)
        return expenses.filter { expense ->
            val haystack = normalize(listOf(
                expense.title, expense.category, expense.kind, expense.payer, expense.debtor,
                expense.purchaseDate, formatPurchaseDate(expense.purchaseDate),
                if (expense.isPaid) "pago quitado" else "aberto pendente",
                if (expense.isArrears) "atraso vencido" else ""
            ).joinToString(" "))
            terms.all(haystack::contains)
        }
    }

    /** Sorts only the displayed projection; the original expense list remains unchanged. */
    fun sortExpenses(expenses: List<Expense>, order: String?): List<Expense> {
        return when (order?.trim()) {
            "Maior valor" -> expenses.sortedWith(compareByDescending<Expense> { it.amount }.thenBy { it.title.lowercase(Locale.ROOT) })
            "Menor valor" -> expenses.sortedWith(compareBy<Expense> { it.amount }.thenBy { it.title.lowercase(Locale.ROOT) })
            "Descrição A–Z" -> expenses.sortedWith(compareBy<Expense> { it.title.lowercase(Locale.ROOT) }.thenByDescending { it.purchaseDate })
            "Mais recentes" -> expenses.sortedWith(compareByDescending<Expense> { it.purchaseDate }.thenBy { it.title.lowercase(Locale.ROOT) })
            else -> expenses.toList()
        }
    }

    /** Presentation-only filter for recurring monthly expenses. */
    fun filterRecurringExpenses(expenses: List<Expense>, onlyRecurring: Boolean): List<Expense> =
        if (onlyRecurring) expenses.filter { it.isRecurring } else expenses.toList()

    /** Presentation-only category filter; blank categories are grouped as "Sem categoria". */
    fun filterExpensesByCategory(expenses: List<Expense>, category: String?): List<Expense> {
        val selected = category?.trim().orEmpty()
        if (selected.isBlank() || selected.equals("Todas", ignoreCase = true)) return expenses.toList()
        return expenses.filter { expense ->
            (expense.category.trim().ifBlank { "Sem categoria" }).equals(selected, ignoreCase = true)
        }
    }

    /** Presentation-only status filter; it never mutates or removes persisted expenses. */
    fun filterExpensesByPaymentStatus(expenses: List<Expense>, status: String?): List<Expense> {
        return when (status?.trim()?.lowercase(Locale.ROOT)) {
            "pagas" -> expenses.filter { it.isPaid }
            "pendentes" -> expenses.filter { !it.isPaid && !it.isArrears }
            "em atraso" -> expenses.filter { !it.isPaid && it.isArrears }
            else -> expenses.toList()
        }
    }

    /** Separates paid and outstanding expense values without changing the supplied rows. */
    fun paymentSummary(expenses: Iterable<Expense>): PaymentSummary {
        var paid = 0L
        var open = 0L
        var paidCount = 0
        var openCount = 0
        expenses.forEach { expense ->
            val amount = expense.amount.coerceAtLeast(0)
            if (expense.isPaid) {
                paid += amount
                paidCount++
            } else {
                open += amount
                openCount++
            }
        }
        return PaymentSummary(paid, open, paidCount, openCount)
    }

    fun debtTotals(expenses: Iterable<Expense>): DebtTotals {
        var anny = 0L
        var rodolpho = 0L
        val thirdPartyTotals = linkedMapOf<String, Pair<String, Long>>()

        expenses.forEach { expense ->
            if (expense.isPaid) return@forEach
            val amount = expense.amount.coerceAtLeast(0)
            when (expense.kind) {
                "Compartilhada", "Filho" -> {
                    val half = amount / 2 + amount % 2
                    if (expense.payer.equals("Rodolpho", ignoreCase = true)) anny += half else rodolpho += half
                }
                "Exclusiva" -> if (!expense.debtor.trim().equals(expense.payer.trim(), ignoreCase = true)) {
                    if (expense.debtor.equals("Anny", ignoreCase = true)) anny += amount else rodolpho += amount
                }
                "Terceiro" -> {
                    val name = expense.debtor.trim().ifBlank { "Outro" }
                    val key = name.lowercase(Locale.ROOT)
                    val old = thirdPartyTotals[key]
                    thirdPartyTotals[key] = (old?.first ?: name) to ((old?.second ?: 0L) + amount)
                }
            }
        }

        return DebtTotals(anny, rodolpho, thirdPartyTotals.values.associate { it.first to it.second })
    }
}
