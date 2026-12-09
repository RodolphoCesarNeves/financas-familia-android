package com.rodolpho.despesasfamilia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinanceMathTest {
    @Test
    fun reportFileNameValidationAcceptsDefaultAndFilteredNames() {
        assertEquals(true, FinanceMath.isValidReportFileName("relatorio-despesas-2026-12-todos.pdf"))
        assertEquals(true, FinanceMath.isValidReportFileName("relatorio-despesas-2026-01-anny.pdf"))
        assertEquals(true, FinanceMath.isValidReportFileName("relatorio-despesas-2027-09-jo-o-silva.pdf"))
    }

    @Test
    fun reportFileNameValidationRejectsInvalidMonthsAndUnsafePaths() {
        assertEquals(false, FinanceMath.isValidReportFileName("relatorio-despesas-2026-00-todos.pdf"))
        assertEquals(false, FinanceMath.isValidReportFileName("relatorio-despesas-2026-13-todos.pdf"))
        assertEquals(false, FinanceMath.isValidReportFileName("../relatorio-despesas-2026-12-todos.pdf"))
        assertEquals(false, FinanceMath.isValidReportFileName("relatorio-despesas-2026-12.pdf"))
        assertEquals(false, FinanceMath.isValidReportFileName("outro-arquivo.pdf"))
    }

    @Test
    fun userFilterOptionsIncludeRegisteredUsersAndRemoveBlanksAndDuplicates() {
        assertEquals(
            listOf("Todos", "Anny", "Rodolpho", "Maya", "João"),
            FinanceMath.userFilterOptions(listOf(" Maya ", "maya", "", "  ", "João", "Anny", "RODOLPHO"))
        )
    }

    @Test
    fun userFilterTodosKeepsEveryExpenseInOriginalOrder() {
        val rows = listOf(
            expense("Compartilhada", 100, payer = "Rodolpho").copy(id = "one"),
            expense("Terceiro", 200, debtor = "Maya").copy(id = "two"),
            expense("Exclusiva", 300, payer = "Anny", debtor = "Anny").copy(id = "three")
        )
        assertEquals(rows, FinanceMath.filterExpensesByUser(rows, "Todos"))
        assertEquals(rows, FinanceMath.filterExpensesByUser(rows, null))
    }

    @Test
    fun userFilterMatchesPayerOrDebtorCaseInsensitively() {
        val rows = listOf(
            expense("Compartilhada", 100, payer = "Rodolpho").copy(id = "rod"),
            expense("Terceiro", 200, payer = "Outro", debtor = "Maya").copy(id = "maya"),
            expense("Exclusiva", 300, payer = "Outro", debtor = "Anny").copy(id = "anny")
        )
        assertEquals(listOf("rod"), FinanceMath.filterExpensesByUser(rows, "rodolpho").map { it.id })
        assertEquals(listOf("anny"), FinanceMath.filterExpensesByUser(rows, "ANNY").map { it.id })
        assertEquals(listOf("maya"), FinanceMath.filterExpensesByUser(rows, "Maya").map { it.id })
        assertEquals(3, rows.size)
        assertEquals(listOf("rod", "maya", "anny"), rows.map { it.id })
    }

    @Test
    fun userFilterDoesNotMatchUnrelatedOrBlankUser() {
        val rows = listOf(expense("Compartilhada", 100, payer = "Rodolpho"))
        assertEquals(emptyList<Expense>(), FinanceMath.filterExpensesByUser(rows, "Maya"))
        assertEquals(rows, FinanceMath.filterExpensesByUser(rows, " "))
    }

    @Test
    fun userFilterTrimsStoredNamesAndSelectedNameWithoutMutatingSource() {
        val row = expense("Terceiro", 250, payer = " Outro ", debtor = "  Maya  ").copy(id = "padded")
        val rows = listOf(row)
        assertEquals(listOf("padded"), FinanceMath.filterExpensesByUser(rows, " Maya ").map { it.id })
        assertEquals(listOf("padded"), FinanceMath.filterExpensesByUser(rows, "Outro").map { it.id })
        assertEquals(" Outro ", rows.single().payer)
        assertEquals("  Maya  ", rows.single().debtor)
    }

    @Test
    fun expenseSearchMatchesDescriptionCategoryPeopleDateAndPaymentStatus() {
        val rows = listOf(
            expense("Supermercado Central", 12500, payer = "Rodolpho").copy(id = "market", category = "Alimentação", purchaseDate = "2026-12-03"),
            expense("Consulta pediatra", 8000, payer = "Anny").copy(id = "doctor", category = "Saúde", isPaid = true),
            expense("Conta de luz", 15000).copy(id = "power", category = "Energia", isArrears = true)
        )
        assertEquals(listOf("market"), FinanceMath.searchExpenses(rows, "supermercado").map { it.id })
        assertEquals(listOf("market"), FinanceMath.searchExpenses(rows, "alimentacao").map { it.id })
        assertEquals(listOf("doctor"), FinanceMath.searchExpenses(rows, "ANNY pago").map { it.id })
        assertEquals(listOf("power"), FinanceMath.searchExpenses(rows, "atraso energia").map { it.id })
        assertEquals(listOf("market"), FinanceMath.searchExpenses(rows, "03/12/2026").map { it.id })
        assertEquals(rows, FinanceMath.searchExpenses(rows, "  "))
        assertEquals(emptyList<Expense>(), FinanceMath.searchExpenses(rows, "inexistente"))
        assertEquals(3, rows.size)
    }

    @Test
    fun paymentStatusFilterSeparatesPaidPendingAndOverdueWithoutMutatingRows() {
        val paid = expense("Pago", 100, payer = "Anny").copy(id = "paid", isPaid = true)
        val pending = expense("Pendente", 200).copy(id = "pending")
        val overdue = expense("Atrasado", 300).copy(id = "late", isArrears = true)
        val rows = listOf(paid, pending, overdue)
        assertEquals(listOf("paid"), FinanceMath.filterExpensesByPaymentStatus(rows, "Pagas").map { it.id })
        assertEquals(listOf("pending"), FinanceMath.filterExpensesByPaymentStatus(rows, "Pendentes").map { it.id })
        assertEquals(listOf("late"), FinanceMath.filterExpensesByPaymentStatus(rows, "Em atraso").map { it.id })
        assertEquals(rows, FinanceMath.filterExpensesByPaymentStatus(rows, "Todas"))
        assertEquals(rows, FinanceMath.filterExpensesByPaymentStatus(rows, "desconhecido"))
        assertEquals(true, paid.isPaid)
        assertEquals(false, pending.isPaid)
        assertEquals(true, overdue.isArrears)
        assertEquals(3, rows.size)
    }

    @Test
    fun expenseSortingSupportsAmountDescriptionAndDateWithoutMutatingSource() {
        val older = expense("Compartilhada", 900).copy(id = "older", title = "Zebra", purchaseDate = "2026-10-01")
        val expensive = expense("Compartilhada", 3_500).copy(id = "expensive", title = "Mercado", purchaseDate = "2026-11-01")
        val newer = expense("Compartilhada", 1_200).copy(id = "newer", title = "Açougue", purchaseDate = "2026-12-01")
        val rows = listOf(older, expensive, newer)

        assertEquals(listOf("expensive", "newer", "older"), FinanceMath.sortExpenses(rows, "Maior valor").map { it.id })
        assertEquals(listOf("older", "newer", "expensive"), FinanceMath.sortExpenses(rows, "Menor valor").map { it.id })
        assertEquals(listOf("newer", "expensive", "older"), FinanceMath.sortExpenses(rows, "Descrição A–Z").map { it.id })
        assertEquals(listOf("newer", "expensive", "older"), FinanceMath.sortExpenses(rows, "Mais recentes").map { it.id })
        assertEquals(rows, FinanceMath.sortExpenses(rows, "Ordem padrão"))
        assertEquals(listOf("older", "expensive", "newer"), rows.map { it.id })
    }

    @Test
    fun groupedExpenseSortingIsAppliedInsideEachPayerGroup() {
        val older = expense("Compartilhada", 900, payer = "Anny").copy(id = "older", title = "Zebra", purchaseDate = "2026-10-01")
        val newer = expense("Compartilhada", 3_500, payer = "Anny").copy(id = "newer", title = "Mercado", purchaseDate = "2026-12-01")
        val groups = FinanceMath.groupExpensesByUser(listOf(older, newer), "Maior valor")
        assertEquals(listOf("newer", "older"), groups.single().expenses.map { it.id })
    }

    @Test
    fun categoryFilterMatchesIgnoringCaseAndKeepsUncategorizedRowsSelectable() {
        val food = expense("Compartilhada", 100).copy(id = "food", category = "Alimentação")
        val health = expense("Compartilhada", 200).copy(id = "health", category = "Saúde")
        val blank = expense("Compartilhada", 300).copy(id = "blank", category = " ")
        val rows = listOf(food, health, blank)
        assertEquals(listOf("food"), FinanceMath.filterExpensesByCategory(rows, "alimentação").map { it.id })
        assertEquals(listOf("blank"), FinanceMath.filterExpensesByCategory(rows, "Sem categoria").map { it.id })
        assertEquals(rows, FinanceMath.filterExpensesByCategory(rows, "Todas"))
        assertEquals(rows, FinanceMath.filterExpensesByCategory(rows, null))
        assertEquals(listOf("food", "health", "blank"), rows.map { it.id })
    }

    @Test
    fun backupParserRecognizesOnlyKnownBackupKeysOrExplicitSchema() {
        assertEquals(true, FinanceMath.hasRecognizedBackupKeys(setOf("schemaVersion")))
        assertEquals(true, FinanceMath.hasRecognizedBackupKeys(setOf("2026-12")))
        assertEquals(true, FinanceMath.hasRecognizedBackupKeys(setOf("extra_users")))
        assertEquals(true, FinanceMath.hasRecognizedBackupKeys(setOf("expense_categories")))
        assertEquals(false, FinanceMath.hasRecognizedBackupKeys(emptySet()))
        assertEquals(false, FinanceMath.hasRecognizedBackupKeys(setOf("random", "metadata")))
        assertEquals(false, FinanceMath.hasRecognizedBackupKeys(setOf("2026-13")))
    }

    @Test
    fun backupSchemaAcceptsLegacyAndKnownVersionsButRejectsInvalidOrFutureVersions() {
        assertEquals(true, FinanceMath.isSupportedBackupSchema(null))
        assertEquals(true, FinanceMath.isSupportedBackupSchema(1))
        assertEquals(true, FinanceMath.isSupportedBackupSchema(2))
        assertEquals(false, FinanceMath.isSupportedBackupSchema(0))
        assertEquals(false, FinanceMath.isSupportedBackupSchema(-1))
        assertEquals(false, FinanceMath.isSupportedBackupSchema(3))
        assertEquals(false, FinanceMath.isSupportedBackupSchema(99))
    }


    @Test
    fun parsesBrazilianAndDecimalAmountsWithoutLosingCents() {
        assertEquals(123456L, FinanceMath.parseMoneyToCents("R$ 1.234,56"))
        assertEquals(1250L, FinanceMath.parseMoneyToCents("12.50"))
        assertEquals(123400L, FinanceMath.parseMoneyToCents("1.234"))
        assertNull(FinanceMath.parseMoneyToCents("12,3,4"))
        assertNull(FinanceMath.parseMoneyToCents("-10,00"))
    }

    @Test
    fun installmentAmountsAddUpExactlyIncludingRemainderCents() {
        val parts = (1..3).map { FinanceMath.installmentAmount(10_000, 3, it) }
        assertEquals(listOf(3_334L, 3_333L, 3_333L), parts)
        assertEquals(10_000L, parts.sum())
    }

    @Test
    fun payingInstallmentCreatesNextMonthValueAndRemovesLastInstallment() {
        val first = Expense(
            title = "Compra", amount = 3_334, kind = "Compartilhada", payer = "Rodolpho",
            debtor = "", category = "", installmentAmount = 3_334, remaining = 3,
            totalAmount = 10_000, installmentNumber = 1, totalInstallments = 3
        )
        val second = FinanceMath.nextInstallment(first)!!
        val third = FinanceMath.nextInstallment(second)!!

        assertEquals(3_333L, second.amount)
        assertEquals(2, second.remaining)
        assertEquals(2, second.installmentNumber)
        assertEquals(3_333L, third.amount)
        assertEquals(1, third.remaining)
        assertEquals(null, FinanceMath.nextInstallment(third))
        assertEquals(10_000L, first.amount + second.amount + third.amount)
    }

    @Test
    fun markingExpensePaidKeepsHistoryAndExcludesItFromOpenDebts() {
        val current = Expense(
            id = "history", title = "Compra", amount = 3_334, kind = "Compartilhada", payer = "Rodolpho",
            debtor = "", category = "Alimentação", installmentAmount = 3_334, remaining = 3,
            totalAmount = 10_000, installmentNumber = 1, totalInstallments = 3
        )
        val paid = FinanceMath.markExpensePaid(listOf(current), "history")!!

        assertEquals(1, paid.updatedCurrentMonthExpenses.size)
        assertEquals(true, paid.updatedCurrentMonthExpenses.single().isPaid)
        assertEquals(0L, FinanceMath.debtTotals(paid.updatedCurrentMonthExpenses).annyOwes)
        assertEquals(3_333L, paid.nextMonthInstallment?.amount)
        assertEquals(2, paid.nextMonthInstallment?.remaining)
        assertEquals(null, FinanceMath.markExpensePaid(paid.updatedCurrentMonthExpenses, "history"))

        val last = paid.nextMonthInstallment!!.copy(installmentNumber = 3, remaining = 1)
        val finalPayment = FinanceMath.markExpensePaid(listOf(last), last.id)!!
        assertEquals(true, finalPayment.updatedCurrentMonthExpenses.single().isPaid)
        assertEquals(null, finalPayment.nextMonthInstallment)
    }

    @Test
    fun unpaidRowsRollForwardIdempotentlyAndPaidRowsStayBehind() {
        val unpaid = Expense(
            id = "unpaid", title = "Conta", amount = 7_500, kind = "Compartilhada", payer = "Rodolpho",
            debtor = "", category = "Energia", installmentAmount = 7_500, remaining = 2,
            totalAmount = 15_000, installmentNumber = 1, totalInstallments = 2
        )
        val alreadyPaid = unpaid.copy(id = "paid", title = "Quitada", isPaid = true)
        val nextMonth = FinanceMath.carryForwardUnpaid(listOf(unpaid, alreadyPaid), emptyList())

        assertEquals(1, nextMonth.size)
        assertEquals("unpaid", nextMonth.single().id)
        assertEquals(true, nextMonth.single().isArrears)
        assertEquals(false, nextMonth.single().isPaid)
        assertEquals(1, nextMonth.single().installmentNumber)
        assertEquals(2, nextMonth.single().remaining)

        val followingMonth = FinanceMath.carryForwardUnpaid(nextMonth, nextMonth)
        assertEquals(1, followingMonth.size)
        val paidInSecondMonth = followingMonth.single().copy(isPaid = true)
        val thirdMonth = FinanceMath.carryForwardUnpaid(nextMonth, listOf(paidInSecondMonth))
        assertEquals(true, thirdMonth.single().isPaid)
    }

    @Test
    fun settledArrearsAreRemovedFromFutureStatementsButPaidHistoryRemains() {
        val source = expense(kind = "Compartilhada", amount = 4_000).copy(id = "debt")
        val future = listOf(
            source.copy(isArrears = true),
            source.copy(isArrears = true, isPaid = true),
            source.copy(id = "new-installment", isArrears = false)
        )
        val afterPayment = FinanceMath.removeUnpaidArrears(future, "debt")

        assertEquals(2, afterPayment.size)
        assertEquals(true, afterPayment.first().isPaid)
        assertEquals("new-installment", afterPayment.last().id)
    }

    @Test
    fun netSettlementHandlesBothDirectionsAndEqualBalances() {
        val rodolphoPays = FinanceMath.debtTotals(
            listOf(
                expense(kind = "Compartilhada", amount = 9_000, payer = "Rodolpho"),
                expense(kind = "Compartilhada", amount = 10_000, payer = "Anny")
            )
        )
        assertEquals(4_500L, rodolphoPays.annyOwes)
        assertEquals(5_000L, rodolphoPays.rodolphoOwes)
        assertEquals("Rodolpho", rodolphoPays.settlementPayer)
        assertEquals("Anny", rodolphoPays.settlementReceiver)
        assertEquals(500L, rodolphoPays.settlementAmount)

        val annyPays = FinanceMath.debtTotals(
            listOf(
                expense(kind = "Compartilhada", amount = 10_000, payer = "Rodolpho"),
                expense(kind = "Compartilhada", amount = 9_000, payer = "Anny")
            )
        )
        assertEquals("Anny", annyPays.settlementPayer)
        assertEquals("Rodolpho", annyPays.settlementReceiver)
        assertEquals(500L, annyPays.settlementAmount)

        val equal = FinanceMath.debtTotals(
            listOf(
                expense(kind = "Compartilhada", amount = 9_000, payer = "Rodolpho"),
                expense(kind = "Compartilhada", amount = 9_000, payer = "Anny")
            )
        )
        assertEquals(null, equal.settlementPayer)
        assertEquals(0L, equal.settlementAmount)
    }

    @Test
    fun categoryIconsFollowCategoryAndIgnoreAccentsAndCase() {
        assertEquals("🍷", FinanceMath.categoryIcon("BEBIDA"))
        assertEquals("🍽️", FinanceMath.categoryIcon("Alimentação"))
        assertEquals("🚗", FinanceMath.categoryIcon("Gasolina"))
        assertEquals("⚡", FinanceMath.categoryIcon("Energia elétrica"))
        assertEquals("🎉", FinanceMath.categoryIcon("Festa e show"))
        assertEquals("🏠", FinanceMath.categoryIcon("Hospedagem"))
        assertEquals("🧒", FinanceMath.categoryIcon("Outra", "Filho"))
    }

    @Test
    fun calculatesSharedChildExclusiveAndThirdPartyDebts() {
        val totals = FinanceMath.debtTotals(
            listOf(
                expense(kind = "Compartilhada", amount = 10_000, payer = "Rodolpho"),
                expense(kind = "Filho", amount = 6_000, payer = "Anny"),
                expense(kind = "Exclusiva", amount = 4_500, payer = "Anny", debtor = "Anny"),
                expense(kind = "Exclusiva", amount = 8_000, payer = "Rodolpho", debtor = "Anny"),
                expense(kind = "Terceiro", amount = 2_000, debtor = "Maria"),
                expense(kind = "Terceiro", amount = 3_000, debtor = " maria ")
            )
        )

        assertEquals(13_000L, totals.annyOwes)
        assertEquals(3_000L, totals.rodolphoOwes)
        assertEquals(mapOf("Maria" to 5_000L), totals.thirdPartiesOwe)
    }

    @Test
    fun duplicateDescriptionsGetStablePurchaseOrdinals() {
        assertEquals("Mercado", FinanceMath.duplicateSafeTitle(" Mercado ", emptyList()))
        assertEquals("Mercado 2⁰ compra", FinanceMath.duplicateSafeTitle("mercado", listOf("Mercado")))
        assertEquals("Mercado 3⁰ compra", FinanceMath.duplicateSafeTitle("Mercado", listOf("Mercado", "Mercado 2⁰ compra")))
        assertEquals("Mercado 4⁰ compra", FinanceMath.duplicateSafeTitle("mercado 2⁰ compra", listOf("Mercado", "Mercado 2⁰ compra", "Mercado 3⁰ compra")))
    }

    @Test
    fun purchaseDateFormatsToBrazilianDayMonthYearAndFallsBackForLegacyText() {
        assertEquals("04/12/2026", FinanceMath.formatPurchaseDate("2026-12-04"))
        assertEquals("data inválida", FinanceMath.formatPurchaseDate("data inválida"))
    }

    @Test
    fun categoryWinsForIconsAndDescriptionIsUsedWhenCategoryIsBlank() {
        assertEquals("🍷", FinanceMath.categoryIcon("Bebida", "Compartilhada", "Pizza do Arthur"))
        assertEquals("🍽️", FinanceMath.categoryIcon("", "Compartilhada", "Pizza do Arthur"))
        assertEquals("🚗", FinanceMath.categoryIcon("", "Compartilhada", "Uber para casa"))
    }

    @Test
    fun bulkPaymentMarksEveryOpenRecordAndPreparesOnlyNextUnpaidInstallments() {
        val first = expense("Compartilhada", 3_334).copy(id = "first", seriesId = "installments", totalAmount = 10_000, installmentNumber = 1, totalInstallments = 3, remaining = 3)
        val second = first.copy(id = "second", amount = 3_333, installmentAmount = 3_333, installmentNumber = 2, remaining = 2)
        val alreadyPaid = expense("Filho", 1_000).copy(id = "paid", isPaid = true)
        val result = FinanceMath.markAllPaid(listOf(first, second, alreadyPaid))

        assertEquals(listOf(true, true, true), result.updatedExpenses.map { it.isPaid })
        assertEquals(listOf(1, 2, 1), result.updatedExpenses.map { it.installmentNumber })
        assertEquals(listOf(3_333L, 3_333L), result.nextMonthInstallments.map { it.amount })
        assertEquals(listOf("installments", "installments"), result.nextMonthInstallments.map { it.seriesId })
    }

    @Test
    fun editingInstallmentSeriesRecalculatesFutureRowsAndKeepsPaidHistory() {
        val current = expense("Compartilhada", 3_334).copy(id = "current", seriesId = "series", title = "Compra", totalAmount = 10_000, installmentNumber = 1, totalInstallments = 3, remaining = 3)
        val future = current.copy(id = "future", amount = 3_333, installmentAmount = 3_333, installmentNumber = 2, remaining = 2)
        val excess = future.copy(id = "excess", installmentNumber = 3, remaining = 1)
        val paid = current.copy(id = "past", isPaid = true, amount = 3_334)
        val edited = FinanceMath.editInstallmentSeries(listOf(current, future, excess, paid), "current", "Nova compra", 5_000, 2)!!

        assertEquals(3, edited.size)
        assertEquals(listOf(2_500L, 2_500L), edited.take(2).map { it.amount })
        assertEquals(listOf("Nova compra", "Nova compra"), edited.take(2).map { it.title })
        assertEquals(5_000L, edited.first().totalAmount)
        assertEquals(1, edited[1].remaining)
        assertEquals("Compra", edited.last().title)
        assertEquals(3_334L, edited.last().amount)
        assertEquals(null, FinanceMath.editInstallmentSeries(listOf(current), "current", "x", 5_000, 0))
        assertEquals(null, FinanceMath.editInstallmentSeries(listOf(future), "future", "x", 5_000, 1))
    }

    @Test
    fun backupMergeUnionsDifferentRowsAndFlagsDifferentVersionsForChoice() {
        val x = expense("Compartilhada", 1_000).copy(id = "x", title = "Despesa X")
        val w = expense("Compartilhada", 2_000).copy(id = "w", title = "Despesa W")
        val fileX = x.copy(title = "Despesa X alterada", amount = 1_500)
        val appMonths = mapOf("2026-12" to listOf(x))
        val fileMonths = mapOf("2026-12" to listOf(w, fileX))

        val unresolved = FinanceMath.mergeBackupMonths(appMonths, fileMonths)
        assertEquals(setOf("x", "w"), unresolved.months.getValue("2026-12").map { it.id }.toSet())
        assertEquals(2, unresolved.conflicts.size)
        assertEquals("Despesa X", unresolved.months.getValue("2026-12").first { it.id == "x" }.title)

        val key = unresolved.conflicts.single { it.appExists && it.fileExists }.key
        val resolved = FinanceMath.mergeBackupMonths(appMonths, fileMonths, mapOf(key to BackupConflictChoice.FILE))
        assertEquals("Despesa X alterada", resolved.months.getValue("2026-12").first { it.id == "x" }.title)
        assertEquals(1_500L, resolved.months.getValue("2026-12").first { it.id == "x" }.amount)
    }

    @Test
    fun markExpenseUnpaidRevertsPaidStatusAndLeavesOtherRowsUnchanged() {
        val paid = expense("Compartilhada", 2_000).copy(id = "paid", isPaid = true)
        val open = expense("Filho", 1_000).copy(id = "open")
        val reverted = FinanceMath.markExpenseUnpaid(listOf(paid, open), "paid")!!
        assertEquals(false, reverted.first { it.id == "paid" }.isPaid)
        assertEquals(open, reverted.first { it.id == "open" })
        assertNull(FinanceMath.markExpenseUnpaid(listOf(open), "missing"))
    }

    @Test
    fun backupMergeSurfacesRowsAddedOrDeletedOnOnlyOneSideAndHonorsChoice() {
        val appOnly = expense("Compartilhada", 1_000).copy(id = "app-only")
        val fileOnly = expense("Filho", 2_000).copy(id = "file-only")
        val app = mapOf("2026-12" to listOf(appOnly))
        val file = mapOf("2026-12" to listOf(fileOnly))
        val unresolved = FinanceMath.mergeBackupMonths(app, file)
        assertEquals(2, unresolved.conflicts.size)
        assertEquals(setOf("app-only", "file-only"), unresolved.months.getValue("2026-12").map { it.id }.toSet())
        val choices = unresolved.conflicts.associate { conflict ->
            conflict.key to if (conflict.appExists) BackupConflictChoice.FILE else BackupConflictChoice.APP
        }
        val resolved = FinanceMath.mergeBackupMonths(app, file, choices)
        assertEquals(emptyList<Expense>(), resolved.months.getValue("2026-12"))
    }

    @Test
    fun backupMergeIdentifiesDeletedAppRowAsFileMissing() {
        val row = expense("Compartilhada", 1_000).copy(id = "deleted-in-file")
        val conflict = FinanceMath.mergeBackupMonths(
            mapOf("2026-12" to listOf(row)), mapOf("2026-12" to emptyList())
        ).conflicts.single()
        assertEquals(true, conflict.appExists)
        assertEquals(false, conflict.fileExists)
    }

    @Test
    fun reportSummaryIncludesPaidOpenRowsAndPurchaseDate() {
        val paid = expense("Filho", 1_250).copy(title = "Escola", isPaid = true, purchaseDate = "2026-12-04")
        val open = expense("Compartilhada", 3_000).copy(title = "Mercado", purchaseDate = "2026-12-03")
        val lines = FinanceMath.reportLines(listOf(paid, open))
        assertEquals("Registros: 2", lines[1])
        assertEquals("Total pago: 1250", lines[3])
        assertEquals("Total em aberto: 3000", lines[4])
        assert(lines.any { it.contains("Escola · 04/12/2026") && it.endsWith("PAGO") })
        assert(lines.any { it.contains("Mercado · 03/12/2026") && it.endsWith("EM ABERTO") })
    }

    @Test
    fun backupMergeKeepsMonthsSeparateAndIsIdempotent() {
        val december = expense("Compartilhada", 1_250).copy(id = "dec", title = "Dezembro")
        val january = expense("Filho", 2_500).copy(id = "jan", title = "Janeiro")
        val fileOnly = expense("Exclusiva", 3_000).copy(id = "remote", title = "Importada")
        val app = mapOf("2026-12" to listOf(december), "2027-01" to listOf(january))
        val file = mapOf("2026-12" to listOf(fileOnly), "2027-02" to listOf(fileOnly.copy(id = "feb")))
        val merged = FinanceMath.mergeBackupMonths(app, file)
        assertEquals(setOf("2026-12", "2027-01", "2027-02"), merged.months.keys)
        assertEquals(setOf("dec", "remote"), merged.months.getValue("2026-12").map { it.id }.toSet())
        assertEquals(listOf("jan"), merged.months.getValue("2027-01").map { it.id })
        assertEquals(listOf("feb"), merged.months.getValue("2027-02").map { it.id })
        val repeated = FinanceMath.mergeBackupMonths(merged.months, file)
        assertEquals(merged.months, repeated.months)
        assertEquals(2, repeated.conflicts.size)
    }

    @Test
    fun backupMergeResolvesSeveralConflictsIndependentlyAndPreservesUnchangedRows() {
        val first = expense("Compartilhada", 1_000).copy(id = "first", title = "Primeira")
        val second = expense("Filho", 2_000).copy(id = "second", title = "Segunda")
        val untouched = expense("Exclusiva", 3_000).copy(id = "untouched", title = "Sem conflito")
        val remoteFirst = first.copy(amount = 1_100, title = "Primeira arquivo")
        val remoteSecond = second.copy(amount = 2_200, title = "Segunda arquivo")
        val local = mapOf("2026-12" to listOf(first, second, untouched))
        val remote = mapOf("2026-12" to listOf(remoteFirst, remoteSecond))
        val unresolved = FinanceMath.mergeBackupMonths(local, remote)
        assertEquals(3, unresolved.conflicts.size)
        val choices = unresolved.conflicts.associate { conflict ->
            conflict.key to if (conflict.appExpense.id == "first") BackupConflictChoice.FILE else BackupConflictChoice.APP
        }
        val resolved = FinanceMath.mergeBackupMonths(local, remote, choices).months.getValue("2026-12")
        assertEquals("Primeira arquivo", resolved.first { it.id == "first" }.title)
        assertEquals(1_100L, resolved.first { it.id == "first" }.amount)
        assertEquals("Segunda", resolved.first { it.id == "second" }.title)
        assertEquals(2_000L, resolved.first { it.id == "second" }.amount)
        assertEquals(untouched, resolved.first { it.id == "untouched" })
    }

    @Test
    fun reportTableRowsAreChronologicalAndExposeAllRequestedColumns() {
        val arrears = expense("Terceiro", 4_500, debtor = "Maria").copy(
            id = "arrears", title = "Conta antiga", category = "Serviços", purchaseDate = "2026-12-01", isArrears = true
        )
        val paidInstallment = expense("Filho", 2_000, payer = "Anny").copy(
            id = "paid", title = "Escola", category = "Educação", purchaseDate = "2026-12-02",
            isPaid = true, totalInstallments = 3, installmentNumber = 2
        )
        val open = expense("Compartilhada", 1_000).copy(
            id = "open", title = "Mercado", category = "", purchaseDate = "2026-12-03"
        )
        val rows = FinanceMath.reportRows(listOf(open, paidInstallment, arrears))
        assertEquals(listOf("arrears", "paid", "open"), rows.map { it.expenseId })
        assertEquals("01/12/2026", rows[0].purchaseDate)
        assertEquals("Conta antiga", rows[0].description)
        assertEquals("Devedor: Maria", rows[0].detail)
        assertEquals("Serviços", rows[0].category)
        assertEquals("ATRASO", rows[0].status)
        assertEquals("Parc. 2/3", rows[1].installmentLabel)
        assertEquals("Anny", rows[1].payer)
        assertEquals("PAGO", rows[1].status)
        assertEquals("Sem categoria", rows[2].category)
        assertEquals(1_000L, rows[2].amountCents)
        assertEquals("ABERTO", rows[2].status)
    }

    @Test
    fun categoryTotalsGroupCaseInsensitivelySortByAmountAndLabelMissingCategories() {
        val rows = listOf(
            expense("Compartilhada", 2_500).copy(category = "Alimentação"),
            expense("Filho", 1_000).copy(category = "alimentação"),
            expense("Exclusiva", 4_000).copy(category = "Educação"),
            expense("Terceiro", 500).copy(category = " ")
        )

        assertEquals(
            listOf("Educação" to 4_000L, "Alimentação" to 3_500L, "Sem categoria" to 500L),
            FinanceMath.categoryTotals(rows)
        )
    }

    @Test
    fun categoryTotalsReturnEmptyForNoExpensesAndIgnoreNegativeValues() {
        assertEquals(emptyList<Pair<String, Long>>(), FinanceMath.categoryTotals(emptyList()))
        val rows = listOf(
            expense("Compartilhada", -100).copy(category = "A"),
            expense("Compartilhada", 250).copy(category = "A")
        )
        assertEquals(listOf("A" to 250L), FinanceMath.categoryTotals(rows))
    }

    @Test
    fun userGroupsSeparatePayersAndThirdPartyDebtorsWithoutChangingRows() {
        val rodolpho = expense("Compartilhada", 2_000, payer = "Rodolpho").copy(id = "r")
        val anny = expense("Filho", 1_000, payer = "Anny").copy(id = "a")
        val third = expense("Terceiro", 3_000, debtor = "Maya").copy(id = "m")
        val selectedProjection = listOf(rodolpho, third)

        val groups = FinanceMath.groupExpensesByUser(selectedProjection)

        assertEquals(listOf("Devedor: Maya", "Pago por: Rodolpho"), groups.map { it.title })
        assertEquals(listOf(listOf("m"), listOf("r")), groups.map { group -> group.expenses.map { it.id } })
        assertEquals(listOf(3_000L, 2_000L), groups.map { it.totalCents })
        assertEquals(2, selectedProjection.size)
        assertEquals(1_000L, anny.amount)
    }

    @Test
    fun userGroupsKeepSeparateUsersAndHandleBlankNames() {
        val rows = listOf(
            expense("Compartilhada", 100, payer = "Rodolpho"),
            expense("Exclusiva", 200, payer = "Anny"),
            expense("Terceiro", 300, debtor = " ")
        )
        val groups = FinanceMath.groupExpensesByUser(rows)
        assertEquals(listOf("Devedor: Não informado", "Pago por: Anny", "Pago por: Rodolpho"), groups.map { it.title })
        assertEquals(600L, groups.sumOf { it.totalCents })
        assertEquals(rows.size, groups.sumOf { it.expenses.size })
    }


    @Test
    fun monthlyTrendPreservesChronologyEmptyMonthsAndAppliesUserFilter() {
        val months = listOf(
            "2026-10" to listOf(
                expense("Compartilhada", 1_000, payer = "Rodolpho").copy(category = "Casa"),
                expense("Terceiro", 2_000, payer = "Anny", debtor = "Maya").copy(category = "Saúde")
            ),
            "2026-11" to emptyList(),
            "2026-12" to listOf(
                expense("Exclusiva", 3_500, payer = "Anny", debtor = "Anny").copy(category = "Educação"),
                expense("Compartilhada", 500, payer = "Rodolpho").copy(category = "Casa")
            )
        )
        val trend = FinanceMath.monthlySpendingTrend(months, "Rodolpho")
        assertEquals(listOf("2026-10", "2026-11", "2026-12"), trend.map { it.monthKey })
        assertEquals(listOf(1_000L, 0L, 500L), trend.map { it.totalCents })
        assertEquals(listOf("Casa" to 1_000L), trend.first().categoryTotals)
        assertEquals(emptyList<Pair<String, Long>>(), trend[1].categoryTotals)
        assertEquals(listOf("Casa" to 500L), trend.last().categoryTotals)
        assertEquals(7_000L, months.sumOf { it.second.sumOf(Expense::amount) })
    }

    @Test
    fun monthlyTrendAllUsersIncludesEveryExpenseAndClampsNegativeAmounts() {
        val months = listOf(
            "2026-12" to listOf(
                expense("Compartilhada", 1_200).copy(category = "Alimentação"),
                expense("Compartilhada", -200).copy(category = "Alimentação")
            )
        )
        val trend = FinanceMath.monthlySpendingTrend(months, "Todos")
        assertEquals(1_200L, trend.single().totalCents)
        assertEquals(listOf("Alimentação" to 1_200L), trend.single().categoryTotals)
    }

    @Test
    fun paymentSummarySeparatesPaidAndOpenValuesAndCountsIncludingArrears() {
        val rows = listOf(
            expense("Compartilhada", 12_500).copy(isPaid = true),
            expense("Filho", 3_000),
            expense("Terceiro", 2_500).copy(isArrears = true),
            expense("Exclusiva", -500)
        )

        val summary = FinanceMath.paymentSummary(rows)

        assertEquals(12_500L, summary.paidCents)
        assertEquals(5_500L, summary.openCents)
        assertEquals(1, summary.paidCount)
        assertEquals(3, summary.openCount)
        assertEquals(18_000L, summary.totalCents)
        assertEquals(4, summary.totalCount)
        assertEquals(false, rows[1].isPaid)
        assertEquals(true, rows[2].isArrears)
    }

    @Test
    fun paymentSummaryReturnsZeroForEmptyList() {
        val summary = FinanceMath.paymentSummary(emptyList())
        assertEquals(0L, summary.paidCents)
        assertEquals(0L, summary.openCents)
        assertEquals(0, summary.paidCount)
        assertEquals(0, summary.openCount)
    }

    @Test
    fun recurringExpenseGeneratesOneFreshMonthlyRowAndIsIdempotent() {
        val source = expense("Compartilhada", 1_299).copy(id = "subscription", seriesId = "subscription", title = "Streaming", isPaid = true, isRecurring = true)
        val existing = source.copy(id = "already-next", isPaid = false, purchaseDate = "2027-01-01")
        val generated = FinanceMath.generateRecurringExpenses(listOf(source), emptyList(), java.time.LocalDate.parse("2027-01-18"))
        assertEquals(1, generated.size)
        assertEquals(1_299L, generated.single().amount)
        assertEquals(false, generated.single().isPaid)
        assertEquals("2027-01-01", generated.single().purchaseDate)
        assertEquals("subscription", generated.single().seriesId)
        assertEquals(1, FinanceMath.generateRecurringExpenses(listOf(source), listOf(existing), java.time.LocalDate.parse("2027-01-18")).size)
    }

    @Test
    fun recurringGenerationDoesNotRepeatArrearsOrDisabledExpenses() {
        val disabled = expense("Compartilhada", 1_000).copy(isRecurring = false)
        val arrears = expense("Compartilhada", 2_000).copy(isRecurring = true, isArrears = true)
        assertEquals(emptyList<Expense>(), FinanceMath.generateRecurringExpenses(listOf(disabled, arrears), emptyList(), java.time.LocalDate.parse("2027-02-01")))
    }

    @Test
    fun recurringEditsApplyFromSelectedMonthForwardAndPreserveEarlierHistory() {
        val old = expense("Compartilhada", 1_000).copy(id = "dec", seriesId = "sub", title = "Streaming", isRecurring = true)
        val current = old.copy(id = "jan", purchaseDate = "2027-01-01")
        val future = old.copy(id = "feb", purchaseDate = "2027-02-01")
        val changed = current.copy(title = "Streaming Premium", amount = 1_500, category = "Assinaturas")
        val months = mapOf("2026-12" to listOf(old), "2027-01" to listOf(current), "2027-02" to listOf(future))
        val edited = FinanceMath.updateRecurringFuture(months, "sub", "2027-01", changed, true)
        assertEquals(1_000L, edited.getValue("2026-12").single().amount)
        assertEquals(1_500L, edited.getValue("2027-01").single().amount)
        assertEquals("Streaming Premium", edited.getValue("2027-02").single().title)
        assertEquals("Assinaturas", edited.getValue("2027-02").single().category)
    }

    @Test
    fun recurringBackupMetadataMustSurviveMergeWithoutFalseConflict() {
        val recurring = expense("Compartilhada", 31_456).copy(
            id = "health-plan", seriesId = "health-plan", isRecurring = true
        )
        val app = mapOf("2026-11" to listOf(recurring))
        val file = mapOf("2026-11" to listOf(recurring.copy()))
        val merged = FinanceMath.mergeBackupMonths(app, file)
        assertEquals(0, merged.conflicts.size)
        assertEquals(true, merged.months.getValue("2026-11").single().isRecurring)
    }

    @Test
    fun deletingRecurringSeriesFromSelectedMonthPreservesHistoryAndRemovesAllLaterMonths() {
        val december = expense("Compartilhada", 31_456).copy(id = "dec", seriesId = "health", isRecurring = true)
        val january = december.copy(id = "jan")
        val february = december.copy(id = "feb")
        val months = mapOf(
            "2026-12" to listOf(december),
            "2027-01" to listOf(january),
            "2027-02" to listOf(february)
        )
        val deleted = FinanceMath.deleteRecurringFuture(months, "health", "2027-01")
        assertEquals(1, deleted.getValue("2026-12").size)
        assertEquals(false, deleted.getValue("2026-12").single().isRecurring)
        assertEquals(emptyList<Expense>(), deleted.getValue("2027-01"))
        assertEquals(emptyList<Expense>(), deleted.getValue("2027-02"))
    }

    @Test
    fun recurringGenerationCarriesForwardMonthAfterMonthWithoutDuplicatingSeries() {
        val december = expense("Compartilhada", 1_990).copy(id = "dec", seriesId = "annual-plan", isRecurring = true)
        val january = FinanceMath.generateRecurringExpenses(listOf(december), emptyList(), java.time.LocalDate.parse("2027-01-01")).single()
        val february = FinanceMath.generateRecurringExpenses(listOf(january), emptyList(), java.time.LocalDate.parse("2027-02-01")).single()
        assertEquals("annual-plan", january.seriesId)
        assertEquals("annual-plan", february.seriesId)
        assertEquals(1_990L, february.amount)
        assertEquals(false, january.id == february.id)
    }

    @Test
    fun enablingRecurrenceWhileEditingAnExistingOneTimeExpenseUpdatesSelectedMonth() {
        val oneTime = expense("Compartilhada", 2_000).copy(id = "once", seriesId = "once", title = "Plano")
        val updated = oneTime.copy(amount = 2_500, title = "Plano mensal", isRecurring = true)
        val result = FinanceMath.updateRecurringFuture(mapOf("2027-01" to listOf(oneTime)), "once", "2027-01", updated, true)
        assertEquals(true, result.getValue("2027-01").single().isRecurring)
        assertEquals(2_500L, result.getValue("2027-01").single().amount)
        assertEquals("Plano mensal", result.getValue("2027-01").single().title)
    }

    @Test
    fun disablingRecurringStopsFutureRowsButKeepsSelectedMonthAndPast() {
        val past = expense("Compartilhada", 1_000).copy(id = "dec", seriesId = "sub", isRecurring = true)
        val current = past.copy(id = "jan")
        val future = past.copy(id = "feb")
        val months = mapOf("2026-12" to listOf(past), "2027-01" to listOf(current), "2027-02" to listOf(future))
        val stopped = FinanceMath.updateRecurringFuture(months, "sub", "2027-01", current.copy(isRecurring = false), false)
        assertEquals(1, stopped.getValue("2026-12").size)
        assertEquals(false, stopped.getValue("2027-01").single().isRecurring)
        assertEquals(emptyList<Expense>(), stopped.getValue("2027-02"))
    }

    @Test
    fun recurringFilterShowsOnlyRecurringRowsWithoutMutatingSource() {
        val recurring = expense("Compartilhada", 1_000).copy(id = "rec", isRecurring = true)
        val regular = expense("Compartilhada", 2_000).copy(id = "regular", isRecurring = false)
        val source = listOf(recurring, regular)

        val filtered = FinanceMath.filterRecurringExpenses(source, true)
        val all = FinanceMath.filterRecurringExpenses(source, false)

        assertEquals(listOf("rec"), filtered.map { it.id })
        assertEquals(listOf("rec", "regular"), all.map { it.id })
        assertEquals(2, source.size)
        assertEquals(false, source[1].isRecurring)
    }

    @Test
    fun acceptingAllFileChangesOnFreshInstallImportsEveryExpenseWithoutIndividualChoices() {
        val fileRows = listOf(
            expense("Compartilhada", 1_000).copy(id = "one", title = "Mercado"),
            expense("Filho", 2_500).copy(id = "two", title = "Escola")
        )
        val appMonths = emptyMap<String, List<Expense>>()
        val fileMonths = mapOf("2026-12" to fileRows)
        val initial = FinanceMath.mergeBackupMonths(appMonths, fileMonths)
        val acceptAllFileChanges = initial.conflicts.associate { it.key to BackupConflictChoice.FILE }

        val result = FinanceMath.mergeBackupMonths(appMonths, fileMonths, acceptAllFileChanges)

        assertEquals(2, initial.conflicts.size)
        assertEquals(fileRows, result.months.getValue("2026-12"))
    }

    @Test
    fun acceptingAllFileChangesReplacesConflictingRowsAndAppliesFileDeletions() {
        val localChanged = expense("Compartilhada", 1_000).copy(id = "changed", title = "Título local")
        val localDeleted = expense("Compartilhada", 2_000).copy(id = "deleted")
        val fileChanged = localChanged.copy(amount = 1_500, title = "Título do JSON")
        val appMonths = mapOf("2026-12" to listOf(localChanged, localDeleted))
        val fileMonths = mapOf("2026-12" to listOf(fileChanged))
        val initial = FinanceMath.mergeBackupMonths(appMonths, fileMonths)
        val acceptFile = initial.conflicts.associate { it.key to BackupConflictChoice.FILE }

        val result = FinanceMath.mergeBackupMonths(appMonths, fileMonths, acceptFile)

        assertEquals(2, initial.conflicts.size)
        assertEquals(listOf(fileChanged), result.months.getValue("2026-12"))
    }

    @Test
    fun reviewingIndividuallyCanKeepLocalVersionAndLocalOnlyRows() {
        val localChanged = expense("Compartilhada", 1_000).copy(id = "same", title = "Local")
        val localOnly = expense("Filho", 2_000).copy(id = "local-only")
        val fileChanged = localChanged.copy(amount = 1_500, title = "JSON")
        val fileOnly = expense("Terceiro", 3_000, debtor = "Maya").copy(id = "file-only")
        val appMonths = mapOf("2026-12" to listOf(localChanged, localOnly))
        val fileMonths = mapOf("2026-12" to listOf(fileChanged, fileOnly))
        val initial = FinanceMath.mergeBackupMonths(appMonths, fileMonths)
        val keepLocal = initial.conflicts.associate { it.key to BackupConflictChoice.APP }

        val result = FinanceMath.mergeBackupMonths(appMonths, fileMonths, keepLocal)

        assertEquals(localChanged, result.months.getValue("2026-12").first { it.id == "same" })
        assertEquals(localOnly, result.months.getValue("2026-12").first { it.id == "local-only" })
        assertEquals(null, result.months.getValue("2026-12").firstOrNull { it.id == "file-only" })
    }

    @Test
    fun importingSameBackupAgainIsIdempotentAndDoesNotDuplicateExpenses() {
        val fileRows = listOf(
            expense("Compartilhada", 1_000).copy(id = "one"),
            expense("Filho", 2_000).copy(id = "two")
        )
        val fileMonths = mapOf("2026-12" to fileRows)
        val firstMerge = FinanceMath.mergeBackupMonths(emptyMap(), fileMonths)
        val firstChoices = firstMerge.conflicts.associate { it.key to BackupConflictChoice.FILE }
        val imported = FinanceMath.mergeBackupMonths(emptyMap(), fileMonths, firstChoices).months
        val secondMerge = FinanceMath.mergeBackupMonths(imported, fileMonths)

        assertEquals(fileRows, imported.getValue("2026-12"))
        assertEquals(emptyList<ExpenseConflict>(), secondMerge.conflicts)
        assertEquals(2, secondMerge.months.getValue("2026-12").size)
        assertEquals(listOf("one", "two"), secondMerge.months.getValue("2026-12").map { it.id })
    }

    @Test
    fun csvExportIncludesMonthAmountInstallmentAndSpreadsheetSafeText() {
        val row = expense("Compartilhada", 12345).copy(title = "=SUM(A1:A2)", category = "Alimentação", installmentNumber = 2, totalInstallments = 3, isPaid = true, isRecurring = true)
        val csv = FinanceMath.expensesCsv("2026-12", listOf(row))
        assertEquals(true, csv.startsWith("\uFEFF\"Mês\";"))
        assertEquals(true, csv.contains("\"'=SUM(A1:A2)\""))
        assertEquals(true, csv.contains("\"123,45\""))
        assertEquals(true, csv.contains("\"2/3\";\"Paga\";\"Não\";\"Sim\""))
        assertEquals(true, csv.endsWith("\r\n"))
    }

    @Test
    fun csvExportNeutralizesFormulaMarkersAfterLeadingWhitespaceAndEscapesDelimiters() {
        val row = expense("Compartilhada", 2_500).copy(
            title = " \t=HYPERLINK(\"https://example.invalid\")",
            category = "Casa; \"reforma\""
        )
        val csv = FinanceMath.expensesCsv("2026-12", listOf(row))

        assertEquals(true, csv.contains("\"' \t=HYPERLINK(\"\"https://example.invalid\"\")\""))
        assertEquals(true, csv.contains("\"Casa; \"\"reforma\"\"\""))
    }

    @Test
    fun pdfAndCsvUseTheSameUserFilteredExpenseProjection() {
        val rows = listOf(
            expense("Compartilhada", 2_000, payer = "Rodolpho").copy(id = "rod", title = "Conta Rodolpho"),
            expense("Filho", 1_000, payer = "Anny").copy(id = "anny", title = "Conta Anny"),
            expense("Terceiro", 500, debtor = "Maya").copy(id = "maya", title = "Conta Maya")
        )
        val filtered = FinanceMath.filterExpensesByUser(rows, "Anny")
        val pdfRows = FinanceMath.reportRows(filtered)
        val csv = FinanceMath.expensesCsv("2026-12", filtered)

        assertEquals(listOf("anny"), pdfRows.map { it.expenseId })
        assertEquals(true, csv.contains("Conta Anny"))
        assertEquals(false, csv.contains("Conta Rodolpho"))
        assertEquals(false, csv.contains("Conta Maya"))
    }

    @Test
    fun csvExportRejectsInvalidMonthKey() {
        assertEquals(false, runCatching { FinanceMath.expensesCsv("2026-13", emptyList()) }.isSuccess)
    }
    private fun expense(
        kind: String,
        amount: Long,
        payer: String = "Rodolpho",
        debtor: String = ""
    ) = Expense(
        title = "Teste", amount = amount, kind = kind, payer = payer,
        debtor = debtor, category = "", installmentAmount = amount, remaining = 1
    )
}
