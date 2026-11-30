package com.rodolpho.despesasfamilia

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Locale
import java.util.UUID
import java.text.Normalizer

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
    val isArrears: Boolean = false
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

object FinanceMath {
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

    fun categoryIcon(category: String, kind: String = ""): String {
        val normalized = Normalizer.normalize(category.lowercase(Locale.ROOT), Normalizer.Form.NFD)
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
