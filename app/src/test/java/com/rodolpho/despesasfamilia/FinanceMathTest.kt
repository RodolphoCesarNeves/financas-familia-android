package com.rodolpho.despesasfamilia

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FinanceMathTest {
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
        assertEquals(1, unresolved.conflicts.size)
        assertEquals("Despesa X", unresolved.months.getValue("2026-12").first { it.id == "x" }.title)

        val key = unresolved.conflicts.single().key
        val resolved = FinanceMath.mergeBackupMonths(appMonths, fileMonths, mapOf(key to BackupConflictChoice.FILE))
        assertEquals("Despesa X alterada", resolved.months.getValue("2026-12").first { it.id == "x" }.title)
        assertEquals(1_500L, resolved.months.getValue("2026-12").first { it.id == "x" }.amount)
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
