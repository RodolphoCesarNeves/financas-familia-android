package com.rodolpho.despesasfamilia

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
import android.content.ClipData
import android.net.Uri
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import java.io.OutputStreamWriter
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.Executors

class MainActivity : Activity() {
    companion object {
        private const val REQUEST_LINK_BACKUP = 201
        private const val REQUEST_IMPORT_BACKUP = 202
        private const val REQUEST_EXPORT_BACKUP = 203
        private const val REQUEST_CREATE_BACKUP = 204
        private const val REQUEST_SAVE_REPORT = 205
        private const val REQUEST_SAVE_CSV = 206
        private const val STATE_SELECTED_USER_FILTER = "state_selected_user_filter"
        private const val STATE_EXPENSE_SEARCH = "state_expense_search"
        private const val STATE_PAYMENT_STATUS_FILTER = "state_payment_status_filter"
        private const val STATE_EXPENSE_SORT_ORDER = "state_expense_sort_order"
        private const val STATE_EXPENSE_CATEGORY_FILTER = "state_expense_category_filter"
        private const val STATE_ONLY_RECURRING_FILTER = "state_only_recurring_filter"
    }
    private val green = Color.rgb(20, 83, 45)
    private val greenLight = Color.rgb(220, 252, 231)
    private val canvas = Color.rgb(244, 248, 246)
    private val ink = Color.rgb(29, 45, 38)
    private val muted = Color.rgb(103, 119, 110)
    private val red = Color.rgb(185, 28, 28)
    private val redLight = Color.rgb(254, 226, 226)
    private val amber = Color.rgb(245, 158, 11)
    private val prefs by lazy { getSharedPreferences("family_finances", MODE_PRIVATE) }
    private val backupExecutor by lazy { Executors.newSingleThreadExecutor { task -> Thread(task, "drive-backup").apply { isDaemon = true } } }
    private val monthKeyPattern = Regex("^\\d{4}-(0[1-9]|1[0-2])$")
    private val driveBackupPreference = "drive_backup_uri"
    private val extraUsersPreference = "extra_users"
    private val categoriesPreference = "expense_categories"
    private var month = Calendar.getInstance().get(Calendar.MONTH) + 1
    private var year = Calendar.getInstance().get(Calendar.YEAR)
    // Presentation-only filter; never persisted or synchronized.
    private var selectedUserFilter = "Todos"
    private var expenseSearchQuery = ""
    private var selectedPaymentStatus = "Todas"
    private var selectedExpenseSortOrder = "Ordem padrão"
    private var selectedExpenseCategory = "Todas"
    private var onlyRecurringExpenses = false
    private lateinit var content: LinearLayout
    private var pendingReport: ByteArray? = null
    private var pendingCsv: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        selectedUserFilter = savedInstanceState?.getString(STATE_SELECTED_USER_FILTER) ?: "Todos"
        expenseSearchQuery = savedInstanceState?.getString(STATE_EXPENSE_SEARCH).orEmpty()
        selectedPaymentStatus = savedInstanceState?.getString(STATE_PAYMENT_STATUS_FILTER) ?: "Todas"
        selectedExpenseSortOrder = savedInstanceState?.getString(STATE_EXPENSE_SORT_ORDER) ?: "Ordem padrão"
        selectedExpenseCategory = savedInstanceState?.getString(STATE_EXPENSE_CATEGORY_FILTER) ?: "Todas"
        onlyRecurringExpenses = savedInstanceState?.getBoolean(STATE_ONLY_RECURRING_FILTER) ?: false
        ensureRolloverThrough(month, year)
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(STATE_SELECTED_USER_FILTER, selectedUserFilter)
        outState.putString(STATE_EXPENSE_SEARCH, expenseSearchQuery)
        outState.putString(STATE_PAYMENT_STATUS_FILTER, selectedPaymentStatus)
        outState.putString(STATE_EXPENSE_SORT_ORDER, selectedExpenseSortOrder)
        outState.putString(STATE_EXPENSE_CATEGORY_FILTER, selectedExpenseCategory)
        outState.putBoolean(STATE_ONLY_RECURRING_FILTER, onlyRecurringExpenses)
        super.onSaveInstanceState(outState)
    }

    private fun key(m: Int = month, y: Int = year) = "${y}-${m.toString().padStart(2, '0')}"
    private fun ordinal(m: Int, y: Int) = y * 12 + m - 1
    private fun monthFromOrdinal(value: Int): Pair<Int, Int> = (value % 12 + 1) to (value / 12)

    /** Copies unpaid statement rows forward once per month, without changing the source history. */
    private fun ensureRolloverThrough(targetMonth: Int, targetYear: Int) {
        val savedMonths = prefs.all.keys.mapNotNull { savedKey ->
            if (!monthKeyPattern.matches(savedKey)) null
            else runCatching { ordinal(savedKey.substring(5, 7).toInt(), savedKey.substring(0, 4).toInt()) }.getOrNull()
        }
        if (savedMonths.isEmpty()) return
        var sourceOrdinal = savedMonths.minOrNull() ?: return
        val targetOrdinal = ordinal(targetMonth, targetYear)
        while (sourceOrdinal < targetOrdinal) {
            val (sourceMonth, sourceYear) = monthFromOrdinal(sourceOrdinal)
            val (nextMonth, nextYear) = monthFromOrdinal(sourceOrdinal + 1)
            val source = expenses(sourceMonth, sourceYear)
            val next = expenses(nextMonth, nextYear)
            val rolled = if (source.any { !it.isPaid }) FinanceMath.carryForwardUnpaid(source, next) else next
            val recurring = FinanceMath.generateRecurringExpenses(source, rolled, LocalDate.of(nextYear, nextMonth, 1))
            if (recurring != next) save(recurring, nextMonth, nextYear)
            sourceOrdinal++
        }
    }

    private fun money(cents: Long) = NumberFormat.getCurrencyInstance(Locale.forLanguageTag("pt-BR")).format(cents / 100.0)
    private fun expenses(m: Int = month, y: Int = year): MutableList<Expense> {
        val a = try { JSONArray(prefs.getString(key(m, y), "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until a.length()).mapNotNull { i ->
            try {
                val o = a.getJSONObject(i)
                val amount = o.getLong("amount")
                val remaining = o.optInt("remaining", 1)
                val legacyInstallment = o.optLong("installmentAmount", amount)
                val migratedTotal = legacyInstallment * remaining
                Expense(
                    id = o.getString("id"), title = o.getString("title"), amount = amount,
                    kind = o.getString("kind"), payer = o.getString("payer"), debtor = o.getString("debtor"),
                    category = o.getString("category"), installmentAmount = legacyInstallment,
                    remaining = remaining, totalAmount = o.optLong("totalAmount", migratedTotal),
                    installmentNumber = o.optInt("installmentNumber", 1), totalInstallments = o.optInt("totalInstallments", remaining),
                    isPaid = o.optBoolean("isPaid", false), isArrears = o.optBoolean("isArrears", false),
                    purchaseDate = o.optString("purchaseDate", "${y}-${m.toString().padStart(2, '0')}-01"),
                    seriesId = o.optString("seriesId", o.getString("id")), isRecurring = o.optBoolean("isRecurring", false)
                )
            } catch (_: Exception) { null }
        }.toMutableList()
    }

    private fun save(list: List<Expense>, m: Int = month, y: Int = year, updateBackup: Boolean = true) {
        val a = JSONArray()
        list.forEach { e -> a.put(encodeExpense(e)) }
        prefs.edit().putString(key(m, y), a.toString()).apply()
        if (updateBackup) prefs.getString(driveBackupPreference, null)?.let { savedUri ->
            runCatching { Uri.parse(savedUri) }.getOrNull()?.let { writeBackupToDrive(it, showToast = false) }
        }
    }

    private fun encodeExpense(e: Expense) = JSONObject()
        .put("id", e.id).put("seriesId", e.seriesId).put("title", e.title).put("amount", e.amount)
        .put("kind", e.kind).put("payer", e.payer).put("debtor", e.debtor).put("category", e.category)
        .put("installmentAmount", e.installmentAmount).put("remaining", e.remaining)
        .put("totalAmount", e.totalAmount).put("installmentNumber", e.installmentNumber)
        .put("totalInstallments", e.totalInstallments).put("isPaid", e.isPaid)
        .put("isArrears", e.isArrears).put("purchaseDate", e.purchaseDate).put("isRecurring", e.isRecurring)

    private fun additionalUsers(): MutableList<String> {
        val values = runCatching { JSONArray(prefs.getString(extraUsersPreference, "[]")) }.getOrElse { JSONArray() }
        val seen = mutableSetOf<String>()
        return (0 until values.length()).mapNotNull { values.optString(it).trim().takeIf(String::isNotBlank) }
            .filter { !it.equals("Anny", true) && !it.equals("Rodolpho", true) }
            .filter { seen.add(it.lowercase(Locale.ROOT)) }.toMutableList()
    }

    private fun addAdditionalUser(name: String): Boolean {
        val cleanName = name.trim()
        if (cleanName.isBlank() || cleanName.equals("Anny", true) || cleanName.equals("Rodolpho", true)) return false
        val users = additionalUsers()
        if (users.none { it.equals(cleanName, true) }) users.add(cleanName)
        val array = JSONArray().apply { users.forEach { put(it) } }
        prefs.edit().putString(extraUsersPreference, array.toString()).apply()
        updateLinkedBackup()
        return true
    }

    private fun categories(): MutableList<String> {
        val seen = mutableSetOf<String>()
        val result = mutableListOf<String>()
        fun add(value: String) {
            val clean = value.trim()
            if (clean.isNotEmpty() && seen.add(clean.lowercase(Locale.ROOT))) result.add(clean)
        }
        listOf("Alimentação", "Bebida", "Transporte", "Energia", "Festa/Show", "Aluguel", "Educação", "Saúde", "Outros").forEach(::add)
        runCatching { JSONArray(prefs.getString(categoriesPreference, "[]")) }.getOrElse { JSONArray() }.let { values ->
            (0 until values.length()).forEach { add(values.optString(it)) }
        }
        prefs.all.forEach { (key, value) ->
            if (monthKeyPattern.matches(key) && value is String) runCatching { JSONArray(value) }.getOrNull()?.let { rows ->
                (0 until rows.length()).forEach { index -> add(rows.optJSONObject(index)?.optString("category").orEmpty()) }
            }
        }
        return result
    }

    private fun rememberCategory(name: String) {
        val clean = name.trim()
        if (clean.isBlank()) return
        val saved = runCatching { JSONArray(prefs.getString(categoriesPreference, "[]")) }.getOrElse { JSONArray() }
        if ((0 until saved.length()).any { saved.optString(it).equals(clean, true) }) return
        saved.put(clean)
        prefs.edit().putString(categoriesPreference, saved.toString()).apply()
        updateLinkedBackup()
    }

    private fun updateLinkedBackup() {
        prefs.getString(driveBackupPreference, null)?.let { savedUri ->
            runCatching { Uri.parse(savedUri) }.getOrNull()?.let { writeBackupToDrive(it, showToast = false) }
        }
    }

    private fun label(text: String, size: Float = 15f, color: Int = Color.BLACK, bold: Boolean = false): TextView = TextView(this).apply {
        this.text = text; textSize = size; setTextColor(color); if (bold) setTypeface(null, Typeface.BOLD)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun rounded(color: Int, radius: Int = 18, stroke: Int? = null): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            setColor(color); cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun styleButton(button: Button, background: Int, foreground: Int = Color.WHITE) {
        button.isAllCaps = false
        button.textSize = 13f
        button.setTextColor(foreground)
        button.background = rounded(background, 14)
        button.minHeight = dp(44)
        button.minimumHeight = dp(44)
        button.setPadding(dp(12), dp(5), dp(12), dp(5))
        button.stateListAnimator = null
    }

    private fun styleField(view: View) {
        view.background = rounded(Color.WHITE, 13, Color.rgb(224, 233, 227))
        view.setPadding(dp(13), dp(8), dp(13), dp(8))
    }

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun render() {
        window.statusBarColor = green
        window.navigationBarColor = canvas
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(canvas) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(18))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(10, 83, 55), Color.rgb(22, 130, 87))
            ).apply { cornerRadii = floatArrayOf(0f, 0f, 0f, 0f, dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat(), dp(24).toFloat()) }
        }
        val icon = ImageView(this).apply { setImageResource(R.drawable.ic_finance); contentDescription = "Ícone de finanças"; layoutParams = LinearLayout.LayoutParams(dp(38), dp(38)) }
        header.addView(icon)
        val headerText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
        headerText.addView(TextView(this).apply { text = "Finanças da Família"; textSize = 20f; setTextColor(Color.WHITE); setTypeface(null, Typeface.BOLD) })
        headerText.addView(TextView(this).apply { text = "Despesas do casal e da família"; textSize = 12f; setTextColor(Color.rgb(220, 252, 231)) })
        header.addView(headerText)
        root.addView(header)
        val months = arrayOf("Janeiro", "Fevereiro", "Março", "Abril", "Maio", "Junho", "Julho", "Agosto", "Setembro", "Outubro", "Novembro", "Dezembro")
        val monthBar = LinearLayout(this).apply { gravity = Gravity.CENTER; setPadding(dp(14), dp(10), dp(14), dp(8)); background = rounded(Color.WHITE, 18) }
        val prev = Button(this).apply { text = "‹"; setOnClickListener { shiftMonth(-1) }; styleButton(this, greenLight, green) }
        val next = Button(this).apply { text = "›"; setOnClickListener { shiftMonth(1) }; styleButton(this, greenLight, green) }
        val monthTitle = TextView(this).apply { text = "${months[month - 1].uppercase()} $year"; gravity = Gravity.CENTER; textSize = 17f; setTextColor(green); setTypeface(null, Typeface.BOLD); layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f) }
        val monthHolder = LinearLayout(this).apply { setPadding(dp(14), dp(12), dp(14), dp(8)) }
        monthHolder.addView(monthBar, LinearLayout.LayoutParams(-1, -2))
        monthBar.addView(prev); monthBar.addView(monthTitle); monthBar.addView(next); root.addView(monthHolder)

        val scroll = ScrollView(this)
        content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(2), dp(14), dp(24)) }
        scroll.addView(content); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)

        // Keep the complete list for all write actions; this filter only projects screen/PDF data.
        val list = expenses()
        val filterOptions = FinanceMath.userFilterOptions(additionalUsers())
        // Resolve removed users before calculating the visible projection.
        if (filterOptions.none { it.equals(selectedUserFilter, ignoreCase = true) }) {
            selectedUserFilter = "Todos"
        }
        val visibleList = FinanceMath.filterExpensesByUser(list, selectedUserFilter)
        val filterCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(9), dp(14), dp(9))
            background = rounded(Color.WHITE, 18, Color.rgb(228, 236, 231))
        }
        filterCard.addView(label("FILTRAR DESPESAS POR USUÁRIO", 12f, green, true))
        val userFilterSpinner = Spinner(this).apply {
            adapter = this@MainActivity.adapter(filterOptions.toTypedArray())
            val selectedIndex = filterOptions.indexOfFirst { it.equals(selectedUserFilter, ignoreCase = true) }
            setSelection(if (selectedIndex >= 0) selectedIndex else 0)
            minimumHeight = dp(48)
        }
        userFilterSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = filterOptions.getOrNull(position) ?: "Todos"
                if (!chosen.equals(selectedUserFilter, ignoreCase = true)) {
                    selectedUserFilter = chosen
                    render()
                }
            }
        }
        filterCard.addView(userFilterSpinner)
        filterCard.addView(label("CATEGORIA", 11f, muted, true))
        val categoryOptions = (listOf("Todas") + categories().sortedBy { it.lowercase(Locale.ROOT) } + "Sem categoria").distinctBy { it.lowercase(Locale.ROOT) }.toTypedArray()
        val categorySpinner = Spinner(this).apply {
            adapter = this@MainActivity.adapter(categoryOptions)
            setSelection(categoryOptions.indexOfFirst { it.equals(selectedExpenseCategory, ignoreCase = true) }.coerceAtLeast(0))
            minimumHeight = dp(46)
        }
        categorySpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = categoryOptions.getOrNull(position) ?: "Todas"
                if (chosen != selectedExpenseCategory) { selectedExpenseCategory = chosen; render() }
            }
        }
        filterCard.addView(categorySpinner)
        filterCard.addView(label("SITUAÇÃO DO PAGAMENTO", 11f, muted, true))
        val paymentStatusOptions = arrayOf("Todas", "Pagas", "Pendentes", "Em atraso")
        val paymentStatusSpinner = Spinner(this).apply {
            adapter = this@MainActivity.adapter(paymentStatusOptions)
            setSelection(paymentStatusOptions.indexOf(selectedPaymentStatus).coerceAtLeast(0))
            minimumHeight = dp(46)
        }
        paymentStatusSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = paymentStatusOptions.getOrNull(position) ?: "Todas"
                if (chosen != selectedPaymentStatus) { selectedPaymentStatus = chosen; render() }
            }
        }
        filterCard.addView(paymentStatusSpinner)
        val recurringOnlyCheck = CheckBox(this).apply {
            text = "Mostrar somente despesas recorrentes"
            textSize = 13f
            setTextColor(ink)
            isChecked = onlyRecurringExpenses
            setOnCheckedChangeListener { _, checked ->
                if (checked != onlyRecurringExpenses) { onlyRecurringExpenses = checked; render() }
            }
        }
        filterCard.addView(recurringOnlyCheck)
        filterCard.addView(label("ORDENAR DESPESAS", 11f, muted, true))
        val sortOptions = arrayOf("Ordem padrão", "Maior valor", "Menor valor", "Descrição A–Z", "Mais recentes")
        val sortSpinner = Spinner(this).apply {
            adapter = this@MainActivity.adapter(sortOptions)
            setSelection(sortOptions.indexOf(selectedExpenseSortOrder).coerceAtLeast(0))
            minimumHeight = dp(46)
        }
        sortSpinner.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                val chosen = sortOptions.getOrNull(position) ?: "Ordem padrão"
                if (chosen != selectedExpenseSortOrder) { selectedExpenseSortOrder = chosen; render() }
            }
        }
        filterCard.addView(sortSpinner)
        val searchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val searchInput = EditText(this).apply {
            hint = "Buscar descrição, categoria, pessoa ou status"
            setText(expenseSearchQuery)
            isSingleLine = true
            textSize = 14f
            styleField(this)
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        }
        searchRow.addView(searchInput)
        searchRow.addView(Button(this).apply {
            text = "Buscar"
            styleButton(this, green)
            setOnClickListener { expenseSearchQuery = searchInput.text.toString(); render() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(6) })
        searchRow.addView(Button(this).apply {
            text = "Limpar"
            styleButton(this, greenLight, green)
            setOnClickListener { expenseSearchQuery = ""; render() }
        }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(4) })
        filterCard.addView(searchRow)
        filterCard.addView(Button(this).apply {
            text = "↺  Limpar todos os filtros"
            styleButton(this, greenLight, green)
            setOnClickListener {
                selectedUserFilter = "Todos"
                selectedExpenseCategory = "Todas"
                selectedPaymentStatus = "Todas"
                selectedExpenseSortOrder = "Ordem padrão"
                onlyRecurringExpenses = false
                expenseSearchQuery = ""
                render()
            }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        content.addView(filterCard, cardParams())

        val totals = FinanceMath.debtTotals(visibleList)
        val totalOpen = totals.annyOwes + totals.rodolphoOwes + totals.thirdPartiesOwe.values.sum()
        val summary = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(14), dp(16), dp(14)); background = rounded(Color.WHITE, 22, Color.rgb(228, 236, 231)) }
        val summaryHeading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val summaryIcon = TextView(this).apply { text = "📊"; textSize = 21f; gravity = Gravity.CENTER; background = rounded(greenLight, 14); layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)) }
        summaryHeading.addView(summaryIcon)
        summaryHeading.addView(label("  RESUMO DO MÊS", 15f, green, true))
        summary.addView(summaryHeading)
        val openCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(9), dp(14), dp(9)); background = rounded(redLight, 16) }
        openCard.addView(label("TOTAL EM ABERTO", 12f, red, true))
        openCard.addView(label(money(totalOpen), 25f, red, true))
        val openParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(10) }
        summary.addView(openCard, openParams)
        val debts = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun debtTile(name: String, amount: Long): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(10), dp(7), dp(10), dp(7)); background = rounded(Color.rgb(255, 247, 247), 14)
            addView(label(name, 12f, muted, true)); addView(label(money(amount), 15f, red, true))
        }
        debts.addView(debtTile("Anny deve", totals.annyOwes), LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(5) })
        debts.addView(debtTile("Rodolpho deve", totals.rodolphoOwes), LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(5) })
        summary.addView(debts)
        totals.thirdPartiesOwe.forEach { (name, total) -> summary.addView(label("👤  $name deve: ${money(total)}", 14f, red, true)) }
        val settlementCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(if (totals.settlementPayer == null) greenLight else Color.rgb(255, 247, 237), 14)
        }
        settlementCard.addView(label("ACERTO LÍQUIDO DO CASAL", 11f, muted, true))
        settlementCard.addView(
            label(
                if (totals.settlementPayer == null) "Despesas iguais · ${money(0)}"
                else "${totals.settlementPayer} paga ${totals.settlementReceiver}: ${money(totals.settlementAmount)}",
                16f, if (totals.settlementPayer == null) green else red, true
            )
        )
        summary.addView(settlementCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val paymentSummary = FinanceMath.paymentSummary(visibleList)
        val paymentCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(Color.rgb(248, 250, 249), 14)
        }
        paymentCard.addView(label("PAGAMENTOS DO MÊS", 11f, green, true))
        val paymentValues = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun paymentTile(title: String, amount: Long, count: Int, color: Int): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(title, 10f, muted, true))
            addView(label(money(amount), 16f, color, true))
            addView(label("$count registro(s)", 11f, muted))
        }
        paymentValues.addView(paymentTile("PAGO", paymentSummary.paidCents, paymentSummary.paidCount, green), LinearLayout.LayoutParams(0, -2, 1f))
        paymentValues.addView(paymentTile("EM ABERTO", paymentSummary.openCents, paymentSummary.openCount, red), LinearLayout.LayoutParams(0, -2, 1f))
        paymentCard.addView(paymentValues)
        paymentCard.addView(label("Total lançado: ${money(paymentSummary.totalCents)} · ${paymentSummary.totalCount} registro(s)", 12f, ink, true))
        summary.addView(paymentCard, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        val categoryTotals = FinanceMath.categoryTotals(visibleList)
        if (categoryTotals.isNotEmpty()) {
            summary.addView(label("GASTOS POR CATEGORIA", 11f, green, true), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
            val categoryGrandTotal = categoryTotals.sumOf { it.second }
            categoryTotals.forEach { (categoryName, categoryAmount) ->
                val percent = if (categoryGrandTotal > 0L) (categoryAmount * 100.0 / categoryGrandTotal).toInt() else 0
                val categoryRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                categoryRow.addView(label(categoryName, 13f, ink), LinearLayout.LayoutParams(0, -2, 1f))
                categoryRow.addView(label("$percent%  ·  ${money(categoryAmount)}", 13f, muted, true))
                summary.addView(categoryRow)
            }
        }
        content.addView(summary, cardParams())
        val trendMonths = (5 downTo 0).map { offset ->
            val (trendMonth, trendYear) = monthFromOrdinal(ordinal(month, year) - offset)
            val trendKey = "${trendYear}-${trendMonth.toString().padStart(2, '0')}"
            trendKey to if (prefs.contains(trendKey)) expenses(trendMonth, trendYear).toList() else emptyList()
        }
        val trend = FinanceMath.monthlySpendingTrend(trendMonths, selectedUserFilter)
        val trendCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(13), dp(16), dp(13))
            background = rounded(Color.WHITE, 20, Color.rgb(228, 236, 231))
        }
        trendCard.addView(label("EVOLUÇÃO DOS ÚLTIMOS 6 MESES", 13f, green, true))
        trendCard.addView(label("Total lançado por mês · filtro: $selectedUserFilter", 12f, muted))
        val maxTrend = trend.maxOfOrNull { it.totalCents }?.coerceAtLeast(1L) ?: 1L
        val monthNames = arrayOf("Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez")
        trend.forEach { point ->
            val monthNumber = point.monthKey.substring(5, 7).toInt()
            val monthLabel = "${monthNames[monthNumber - 1]}/${point.monthKey.substring(2, 4)}"
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            heading.addView(label(monthLabel, 12f, ink, true), LinearLayout.LayoutParams(0, -2, 1f))
            heading.addView(label(money(point.totalCents), 12f, muted, true))
            row.addView(heading)
            val track = android.widget.FrameLayout(this).apply {
                background = rounded(Color.rgb(229, 236, 232), 8)
                layoutParams = LinearLayout.LayoutParams(-1, dp(9))
            }
            val availableWidth = (resources.displayMetrics.widthPixels - dp(72)).coerceAtLeast(dp(1))
            val barWidth = (availableWidth * point.totalCents.toDouble() / maxTrend).toInt()
            val fill = View(this).apply {
                background = rounded(green, 8)
                layoutParams = android.widget.FrameLayout.LayoutParams(barWidth.coerceAtLeast(if (point.totalCents > 0) dp(3) else 0), -1)
            }
            track.addView(fill)
            row.addView(track)
            trendCard.addView(row)
        }
        content.addView(trendCard, cardParams())
        content.addView(Button(this).apply {
            text = "✓  Fatura paga · marcar todos os registros"
            styleButton(this, greenLight, green)
            setOnClickListener { confirmInvoicePaid(list) }
        }, cardParams())

        val driveUri = prefs.getString(driveBackupPreference, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val backupStatus = label(
            if (driveUri == null) "Dados salvos neste celular. Exporte um JSON ou vincule um arquivo no Drive para sincronizar."
            else "☁️  Arquivo de backup vinculado. Use Sincronizar para mesclar alterações entre aparelhos.",
            13f, muted
        )
        backupStatus.setOnClickListener {
            if (driveUri == null) chooseDriveBackup()
            else AlertDialog.Builder(this).setItems(arrayOf("Trocar arquivo do Drive", "Desconectar backup")) { _, choice ->
                if (choice == 0) chooseDriveBackup() else {
                    releaseUriPermission(driveUri)
                    prefs.edit().remove(driveBackupPreference).apply(); render()
                    toast("Backup do Drive desconectado. Os dados locais continuam neste aparelho.")
                }
            }.show()
        }
        content.addView(backupStatus)
        val backupRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        backupRow.addView(Button(this).apply {
            text = if (driveUri == null) "Vincular Drive" else "Sincronizar Drive"
            styleButton(this, green)
            setOnClickListener { if (driveUri == null) chooseDriveBackup() else syncBackup(driveUri, writeBack = true) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        backupRow.addView(Button(this).apply { text = "Importar JSON"; styleButton(this, Color.rgb(225, 237, 231), green); setOnClickListener { importBackup() } }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        backupRow.addView(Button(this).apply { text = "Exportar JSON"; styleButton(this, Color.rgb(219, 234, 254), Color.rgb(30, 64, 175)); setOnClickListener { exportBackup() } }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        content.addView(backupRow, cardParams())
        content.addView(Button(this).apply {
            text = "📄  Gerar relatório PDF"
            styleButton(this, Color.rgb(219, 234, 254), Color.rgb(30, 64, 175))
            setOnClickListener { showReportOptions() }
        }, cardParams())

        val addHeading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(4), 0, dp(8)) }
        addHeading.addView(label("✚", 20f, green, true)); addHeading.addView(label("  Adicionar despesa", 18f, ink, true))
        content.addView(addHeading)
        val formCard = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(14)); background = rounded(Color.WHITE, 20, Color.rgb(228, 236, 231)) }
        val titleInput = EditText(this).apply { hint = "Descrição (ex.: mercado, escola)"; isSingleLine = true; styleField(this) }
        val amountInput = EditText(this).apply { hint = "Valor total em R$ (ex.: 125,50)"; inputType = 8194; isSingleLine = true; styleField(this) }
        val kind = Spinner(this).apply { adapter = adapter(arrayOf("Compartilhada (50/50)", "Despesa do filho (50/50)", "Exclusiva de alguém", "Terceiro deve o valor integral")); minimumHeight = dp(50) }
        val payer = Spinner(this).apply { adapter = adapter(arrayOf("Pago por Rodolpho", "Pago por Anny")); minimumHeight = dp(50) }
        val debtor = Spinner(this).apply { adapter = adapter(arrayOf("Escolha quem deve")); minimumHeight = dp(50) }
        val addUser = Button(this).apply { text = "＋ Usuário"; styleButton(this, greenLight, green); visibility = View.GONE }
        val debtorRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; visibility = View.GONE }
        debtorRow.addView(debtor, LinearLayout.LayoutParams(0, -2, 1f))
        debtorRow.addView(addUser, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(8) })
        val category = AutoCompleteTextView(this).apply {
            hint = "Categoria (opcional)"; isSingleLine = true; threshold = 1; styleField(this)
            setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, categories()))
        }
        val parts = EditText(this).apply { hint = "Número de parcelas (1 = à vista)"; inputType = 2; setText("1"); isSingleLine = true; styleField(this) }
        val recurring = CheckBox(this).apply { text = "Despesa recorrente (repetir mensalmente)"; setTextColor(ink); textSize = 14f }
        recurring.setOnCheckedChangeListener { _, checked -> parts.isEnabled = !checked; if (checked) parts.setText("1") }
        var purchaseDate = LocalDate.now()
        val dateButton = Button(this).apply {
            text = "📅  Data da compra: ${FinanceMath.formatPurchaseDate(purchaseDate.toString())}"
            styleButton(this, Color.rgb(239, 246, 255), Color.rgb(30, 64, 175))
            setOnClickListener { showDatePicker(purchaseDate) { chosen -> purchaseDate = chosen; text = "📅  Data da compra: ${FinanceMath.formatPurchaseDate(chosen.toString())}" } }
        }
        listOf(titleInput, amountInput, dateButton, kind, payer, debtorRow, category, parts, recurring).forEach { field ->
            formCard.addView(field, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
        }
        content.addView(formCard, cardParams())
        addUser.setOnClickListener {
            val nameInput = EditText(this).apply { hint = "Nome do novo usuário"; isSingleLine = true; styleField(this) }
            AlertDialog.Builder(this).setTitle("Adicionar usuário")
                .setMessage("As despesas desse usuário serão somadas pelo valor integral.")
                .setView(nameInput).setNegativeButton("Cancelar", null)
                .setPositiveButton("Salvar") { _, _ ->
                    val name = nameInput.text.toString().trim()
                    if (!addAdditionalUser(name)) toast("Informe um nome válido, diferente de Anny e Rodolpho.")
                    else {
                        val users = additionalUsers()
                        debtor.adapter = adapter(users.toTypedArray())
                        debtor.setSelection(users.indexOfFirst { it.equals(name, true) })
                        toast("Usuário $name salvo para seleção nas próximas despesas.")
                    }
                }.show()
        }
        kind.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                payer.visibility = if (position == 3) View.GONE else View.VISIBLE
                debtorRow.visibility = if (position >= 2) View.VISIBLE else View.GONE
                addUser.visibility = if (position == 3) View.VISIBLE else View.GONE
                if (position == 2) debtor.adapter = adapter(arrayOf("Anny", "Rodolpho"))
                if (position == 3) debtor.adapter = adapter(additionalUsers().ifEmpty { listOf("Nenhum usuário. Toque em + Usuário") }.toTypedArray())
            }
        }
        val add = Button(this).apply { text = "＋  Adicionar despesa"; styleButton(this, green) }
        add.setOnClickListener {
            val title = titleInput.text.toString().trim(); val amount = FinanceMath.parseMoneyToCents(amountInput.text.toString()); val count = parts.text.toString().toIntOrNull() ?: 1
            if (title.isEmpty() || amount == null || amount <= 0 || count !in 1..120) { toast("Informe descrição, valor e parcelas válidos."); return@setOnClickListener }
            val pos = kind.selectedItemPosition
            val type = when (pos) { 1 -> "Filho"; 2 -> "Exclusiva"; 3 -> "Terceiro"; else -> "Compartilhada" }
            val who = if (debtor.selectedItemPosition >= 0) debtor.selectedItem.toString().trim() else ""
            if ((pos == 2 && !who.equals("Anny", true) && !who.equals("Rodolpho", true)) || (pos == 3 && (who.isBlank() || who.startsWith("Nenhum usuário")))) { toast("Selecione ou cadastre quem deve a despesa."); return@setOnClickListener }
            val categoryName = category.text.toString().trim()
            rememberCategory(categoryName)
            val current = expenses()
            val effectiveCount = if (recurring.isChecked) 1 else count
            val amountPer = FinanceMath.installmentAmount(amount, effectiveCount, 1)
            val uniqueTitle = FinanceMath.duplicateSafeTitle(title, current.map { it.title })
            current.add(Expense(title = uniqueTitle, amount = amountPer, kind = type, payer = if (payer.selectedItemPosition == 0) "Rodolpho" else "Anny", debtor = if (pos == 2) if (who.equals("anny", true)) "Anny" else "Rodolpho" else if (pos == 3) who else "", category = categoryName, installmentAmount = amountPer, remaining = effectiveCount, totalAmount = amount, installmentNumber = 1, totalInstallments = effectiveCount, purchaseDate = purchaseDate.toString(), isRecurring = recurring.isChecked))
            save(current); render()
        }
        content.addView(add, cardParams())

        val entriesHeading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(4), 0, dp(8)) }
        entriesHeading.addView(label("🧾", 19f)); entriesHeading.addView(label("  Despesas do mês", 18f, ink, true))
        content.addView(entriesHeading)
        if (visibleList.isEmpty()) {
            val empty = TextView(this).apply { text = if (selectedUserFilter.equals("Todos", true)) "Ainda não há despesas neste mês.\nAdicione um lançamento acima para começar." else "Nenhuma despesa encontrada para $selectedUserFilter neste mês."; textSize = 14f; setTextColor(muted); gravity = Gravity.CENTER; setPadding(dp(18), dp(22), dp(18), dp(22)); background = rounded(Color.WHITE, 18) }
            content.addView(empty, cardParams())
        }
        val searchedExpenses = FinanceMath.searchExpenses(visibleList, expenseSearchQuery)
        val categoryFilteredExpenses = FinanceMath.filterExpensesByCategory(searchedExpenses, selectedExpenseCategory)
        val statusFilteredExpenses = FinanceMath.filterExpensesByPaymentStatus(categoryFilteredExpenses, selectedPaymentStatus)
        val recurringFilteredExpenses = FinanceMath.filterRecurringExpenses(statusFilteredExpenses, onlyRecurringExpenses)
        val displayedExpenses = FinanceMath.sortExpenses(recurringFilteredExpenses, selectedExpenseSortOrder)
        if (displayedExpenses.isEmpty() && visibleList.isNotEmpty()) {
            content.addView(label("Nenhuma despesa corresponde à busca: $expenseSearchQuery", 13f, muted), cardParams())
        }
        FinanceMath.groupExpensesByUser(displayedExpenses, selectedExpenseSortOrder).forEach { group ->
            val groupHeader = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(9), dp(12), dp(9))
                background = rounded(greenLight, 14)
            }
            groupHeader.addView(label(group.title, 14f, green, true), LinearLayout.LayoutParams(0, -2, 1f))
            groupHeader.addView(label(money(group.totalCents), 13f, green, true))
            content.addView(groupHeader, cardParams())
            group.expenses.forEach { e ->
            val cardBackground = when { e.isPaid -> greenLight; e.isArrears -> Color.rgb(255, 247, 237); else -> Color.WHITE }
            val cardStroke = when { e.isPaid -> Color.rgb(134, 239, 172); e.isArrears -> Color.rgb(253, 186, 116); else -> Color.rgb(229, 236, 232) }
            val card = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(13), dp(11), dp(13), dp(11)); background = rounded(cardBackground, 19, cardStroke) }
            val expenseHeader = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val badgeColor = when (e.kind) { "Filho" -> Color.rgb(219, 234, 254); "Exclusiva" -> Color.rgb(255, 237, 213); "Terceiro" -> redLight; else -> greenLight }
            val badgeIcon = FinanceMath.categoryIcon(e.category, e.kind, e.title)
            expenseHeader.addView(TextView(this).apply { text = badgeIcon; textSize = 20f; gravity = Gravity.CENTER; background = rounded(badgeColor, 13); layoutParams = LinearLayout.LayoutParams(dp(42), dp(42)) })
            val expenseName = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0); layoutParams = LinearLayout.LayoutParams(0, -2, 1f) }
            expenseName.addView(TextView(this).apply { text = e.title; textSize = 16f; setTextColor(ink); setTypeface(null, Typeface.BOLD); maxLines = 2 })
            expenseName.addView(label(e.category.ifBlank { e.kind }, 12f, muted))
            expenseHeader.addView(expenseName)
            val amountColor = when { e.isPaid -> green; e.isArrears || e.kind == "Terceiro" || e.kind == "Exclusiva" -> red; else -> green }
            expenseHeader.addView(label(money(e.amount), 15f, amountColor, true))
            card.addView(expenseHeader)
            val detail = when(e.kind) {
                "Terceiro" -> "Devido por ${e.debtor} · ${e.category.ifBlank { "Outros" }}"
                "Exclusiva" -> "Exclusiva de ${e.debtor} · paga por ${e.payer}"
                else -> "${e.kind} · paga por ${e.payer}" + if (e.category.isNotBlank()) " · ${e.category}" else ""
            }
            val installmentLabel = if (e.totalInstallments > 1) " · parcela ${e.installmentNumber}/${e.totalInstallments}" else " · à vista"
            val statusLabel = if (e.isPaid) " · PAGO" else if (e.totalInstallments > 1) " · restam ${e.remaining}" else ""
            val visibleDetail = (if (e.isArrears && !e.isPaid) "EM ATRASO · " else "") + detail
            card.addView(label("$visibleDetail$installmentLabel$statusLabel", 13f, if (e.isPaid) green else if (e.isArrears) red else muted, e.isPaid || e.isArrears))
            card.addView(label("📅 Compra em ${FinanceMath.formatPurchaseDate(e.purchaseDate)}", 12f, muted))
            val actions = LinearLayout(this).apply { gravity = Gravity.END; orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, 0) }
            val edit = Button(this).apply { text = "✎ Editar"; styleButton(this, Color.rgb(219, 234, 254), Color.rgb(30, 64, 175)); setOnClickListener { showEditExpense(e) } }
            val delete = Button(this).apply { text = "Excluir"; styleButton(this, redLight, red); setOnClickListener { AlertDialog.Builder(this@MainActivity).setMessage("Excluir ${e.title} e os lançamentos relacionados?").setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ -> if (e.isRecurring) deleteRecurringFromMonthForward(e.seriesId, key()) else deleteExpenseEverywhere(e.seriesId); render() }.show() } }
            val paid = Button(this).apply {
                text = if (e.isPaid) "↶ Reverter" else "✓ Pagar"
                styleButton(this, if (e.isPaid) Color.rgb(254, 243, 199) else green, if (e.isPaid) Color.rgb(146, 64, 14) else Color.WHITE)
                setOnClickListener { if (e.isPaid) undoPaid(e) else markPaid(e) }
            }
            actions.addView(edit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            actions.addView(delete, LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginStart = dp(4) })
            actions.addView(paid, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            card.addView(actions)
            content.addView(card, cardParams())
            }
        }
        if (list.isNotEmpty()) {
            val clear = Button(this).apply { text = "Limpar todas as despesas do mês"; styleButton(this, redLight, red); setOnClickListener { AlertDialog.Builder(this@MainActivity).setMessage("Apagar todas as despesas de ${months[month-1]} e seus atrasos relacionados?").setNegativeButton("Cancelar", null).setPositiveButton("Apagar tudo") { _, _ -> expenses().map { it.id }.distinct().forEach(::deleteExpenseEverywhere); render() }.show() } }
            content.addView(clear, cardParams())
        }
    }

    private fun cardParams() = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
    private fun adapter(values: Array<String>) = ArrayAdapter(this, android.R.layout.simple_spinner_item, values).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    private fun shiftMonth(delta: Int) { val c = Calendar.getInstance().apply { set(year, month - 1, 1); add(Calendar.MONTH, delta) }; month = c.get(Calendar.MONTH) + 1; year = c.get(Calendar.YEAR); ensureRolloverThrough(month, year); render() }

    private fun showDatePicker(initial: LocalDate, onSelected: (LocalDate) -> Unit) {
        DatePickerDialog(this, { _, selectedYear, zeroBasedMonth, day ->
            onSelected(LocalDate.of(selectedYear, zeroBasedMonth + 1, day))
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    private fun confirmInvoicePaid(rows: List<Expense>) {
        if (rows.none { !it.isPaid }) { toast("Todos os registros deste mês já estão pagos."); return }
        AlertDialog.Builder(this)
            .setTitle("Marcar fatura como paga?")
            .setMessage("Todos os registros ainda em aberto de ${key()} serão marcados como pagos. As parcelas seguintes serão lançadas no próximo mês.")
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Fatura paga") { _, _ -> markInvoicePaid() }
            .show()
    }

    private fun markInvoicePaid() {
        val current = expenses()
        val transition = FinanceMath.markAllPaid(current)
        if (current.none { !it.isPaid }) return
        save(transition.updatedExpenses)
        current.filterNot { it.isPaid }.forEach { removeFutureArrears(it.id) }
        if (transition.nextMonthInstallments.isNotEmpty()) {
            val nextDate = Calendar.getInstance().apply { set(year, month - 1, 1); add(Calendar.MONTH, 1) }
            val nextMonth = nextDate.get(Calendar.MONTH) + 1
            val nextYear = nextDate.get(Calendar.YEAR)
            val nextRows = expenses(nextMonth, nextYear)
            transition.nextMonthInstallments.forEach { installment ->
                if (nextRows.none { it.seriesId == installment.seriesId && it.installmentNumber == installment.installmentNumber && !it.isPaid }) {
                    nextRows.add(installment)
                }
            }
            save(nextRows, nextMonth, nextYear)
        }
        toast("Fatura marcada como paga. O histórico foi mantido.")
        render()
    }

    private fun showEditExpense(expense: Expense) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(22), dp(8), dp(22), 0) }
        val title = EditText(this).apply { setText(expense.title); hint = "Descrição"; isSingleLine = true; styleField(this) }
        val amount = EditText(this).apply { setText("%.2f".format(Locale("pt", "BR"), expense.totalAmount / 100.0)); hint = "Valor total em R$"; inputType = 8194; isSingleLine = true; styleField(this) }
        val category = AutoCompleteTextView(this).apply {
            setText(expense.category, false); hint = "Categoria"; isSingleLine = true; threshold = 1; styleField(this)
            setAdapter(ArrayAdapter(this@MainActivity, android.R.layout.simple_dropdown_item_1line, categories()))
        }
        val parts = EditText(this).apply { setText(expense.totalInstallments.toString()); hint = "Número total de parcelas"; inputType = 2; isSingleLine = true; styleField(this); isEnabled = !expense.isRecurring }
        val recurring = CheckBox(this).apply { text = "Despesa recorrente (repetir mensalmente)"; setTextColor(ink); textSize = 14f; isChecked = expense.isRecurring }
        recurring.setOnCheckedChangeListener { _, checked -> parts.isEnabled = !checked; if (checked) parts.setText("1") }
        val date = runCatching { LocalDate.parse(expense.purchaseDate) }.getOrDefault(LocalDate.now())
        var newDate = date
        val dateButton = Button(this).apply {
            text = "📅 ${FinanceMath.formatPurchaseDate(newDate.toString())}"
            styleButton(this, Color.rgb(239, 246, 255), Color.rgb(30, 64, 175))
            setOnClickListener { showDatePicker(newDate) { chosen -> newDate = chosen; text = "📅 ${FinanceMath.formatPurchaseDate(chosen.toString())}" } }
        }
        listOf(title, amount, category, parts, recurring, dateButton).forEach { box.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }) }
        AlertDialog.Builder(this).setTitle("Editar despesa").setView(box)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Salvar") { _, _ ->
                val newTitle = title.text.toString().trim()
                val total = FinanceMath.parseMoneyToCents(amount.text.toString())
                val count = parts.text.toString().toIntOrNull()
                if (newTitle.isBlank() || total == null || total <= 0 || count == null || count !in 1..120 || count < expense.installmentNumber) {
                    toast("Informe descrição, valor e parcelas válidos. O total de parcelas não pode ser menor que a parcela atual.")
                    return@setPositiveButton
                }
                val newCategory = category.text.toString().trim()
                rememberCategory(newCategory)
                if (expense.isRecurring || recurring.isChecked) editRecurringExpense(expense, newTitle, total, newCategory, recurring.isChecked)
                else editExpenseSeries(expense, newTitle, total, count, newDate.toString(), newCategory)
            }.show()
    }

    private fun editRecurringExpense(expense: Expense, title: String, amountCents: Long, category: String, enabled: Boolean) {
        val currentKey = key()
        val updated = expense.copy(title = title, category = category, amount = amountCents, installmentAmount = amountCents,
            totalAmount = amountCents, remaining = 1, installmentNumber = 1, totalInstallments = 1, isRecurring = enabled)
        val monthMap = prefs.all.keys.filter { monthKeyPattern.matches(it) }.associateWith { savedKey ->
            expenses(savedKey.substring(5, 7).toInt(), savedKey.substring(0, 4).toInt())
        }
        val rewritten = FinanceMath.updateRecurringFuture(monthMap, expense.seriesId, currentKey, updated, enabled)
        rewritten.forEach { (monthKey, rows) ->
            val savedYear = monthKey.substring(0, 4).toInt()
            val savedMonth = monthKey.substring(5, 7).toInt()
            if (monthMap[monthKey] != rows) save(rows, savedMonth, savedYear)
        }
        if (currentKey !in rewritten) save(expenses().map { if (it.id == expense.id) updated else it })
        render()
        toast(if (enabled) "Despesa recorrente atualizada a partir deste mês." else "Recorrência desativada. Os meses anteriores foram preservados.")
    }

    private fun editExpenseSeries(expense: Expense, title: String, totalCents: Long, count: Int, purchaseDate: String, category: String) {
        val monthKeys = prefs.all.keys.filter { monthKeyPattern.matches(it) }.sorted()
        monthKeys.forEach { monthKey ->
            val savedYear = monthKey.substring(0, 4).toInt()
            val savedMonth = monthKey.substring(5, 7).toInt()
            val rows = expenses(savedMonth, savedYear)
            val related = rows.filter { it.seriesId == expense.seriesId }
            if (related.isEmpty()) return@forEach
            val rewritten = if (expense.isPaid) {
                rows.map { row ->
                    if (monthKey == key() && row.id == expense.id) {
                        val installmentValue = FinanceMath.installmentAmount(totalCents, count, expense.installmentNumber)
                        row.copy(title = title, category = category, totalAmount = totalCents, amount = installmentValue, installmentAmount = installmentValue, totalInstallments = count, remaining = 0, purchaseDate = purchaseDate)
                    } else row
                }
            } else {
                val clipped = rows.filterNot { it.seriesId == expense.seriesId && !it.isPaid && it.installmentNumber > count }
                val target = clipped.firstOrNull { it.seriesId == expense.seriesId && !it.isPaid && it.installmentNumber >= expense.installmentNumber }
                if (target == null) clipped else FinanceMath.editInstallmentSeries(clipped, target.id, title, totalCents, count)
                    ?.map { row -> if (row.seriesId == expense.seriesId && !row.isPaid && row.installmentNumber >= expense.installmentNumber) row.copy(purchaseDate = purchaseDate, category = category) else row }
                    ?: rows
            }
            if (rewritten != rows) save(rewritten, savedMonth, savedYear)
        }
        render()
        toast("Despesa e parcelas em aberto atualizadas.")
    }

    private fun removeFutureArrears(expenseId: String) {
        val currentOrdinal = ordinal(month, year)
        prefs.all.keys.filter { monthKeyPattern.matches(it) }.mapNotNull { savedKey ->
            runCatching {
                val savedYear = savedKey.substring(0, 4).toInt()
                val savedMonth = savedKey.substring(5, 7).toInt()
                (ordinal(savedMonth, savedYear) to (savedMonth to savedYear))
            }.getOrNull()
        }.filter { it.first > currentOrdinal }.sortedBy { it.first }.forEach { (_, date) ->
            val (savedMonth, savedYear) = date
            val rows = expenses(savedMonth, savedYear)
            val cleaned = FinanceMath.removeUnpaidArrears(rows, expenseId)
            if (cleaned.size != rows.size) save(cleaned, savedMonth, savedYear)
        }
    }

    private fun deleteRecurringFromMonthForward(seriesId: String, fromMonth: String) {
        val monthMap = prefs.all.keys.filter { monthKeyPattern.matches(it) }.associateWith { savedKey ->
            expenses(savedKey.substring(5, 7).toInt(), savedKey.substring(0, 4).toInt())
        }
        val rewritten = FinanceMath.deleteRecurringFuture(monthMap, seriesId, fromMonth)
        rewritten.forEach { (monthKey, rows) ->
            if (monthMap[monthKey] != rows) {
                save(rows, monthKey.substring(5, 7).toInt(), monthKey.substring(0, 4).toInt())
            }
        }
        toast("Despesa recorrente excluída deste mês em diante. O histórico anterior foi preservado.")
    }

    private fun deleteExpenseEverywhere(seriesId: String) {
        prefs.all.keys.filter { monthKeyPattern.matches(it) }.forEach { savedKey ->
            val savedYear = savedKey.substring(0, 4).toIntOrNull() ?: return@forEach
            val savedMonth = savedKey.substring(5, 7).toIntOrNull() ?: return@forEach
            val rows = expenses(savedMonth, savedYear)
            val remainingRows = rows.filterNot { it.seriesId == seriesId }
            if (remainingRows.size != rows.size) save(remainingRows, savedMonth, savedYear)
        }
    }

    private fun undoPaid(e: Expense) {
        if (!e.isPaid) return
        val updated = FinanceMath.markExpenseUnpaid(expenses(), e.id) ?: return
        save(updated)
        if (e.totalInstallments > e.installmentNumber) {
            val c = Calendar.getInstance().apply { set(year, month - 1, 1); add(Calendar.MONTH, 1) }
            val nextMonth = c.get(Calendar.MONTH) + 1
            val nextYear = c.get(Calendar.YEAR)
            val next = expenses(nextMonth, nextYear)
            val removed = next.removeAll { it.seriesId == e.seriesId && it.installmentNumber == e.installmentNumber + 1 && !it.isPaid }
            if (removed) save(next, nextMonth, nextYear)
        }
        toast("Pagamento revertido. A despesa voltou para pendente.")
        render()
    }

    private fun markPaid(e: Expense) {
        val transition = FinanceMath.markExpensePaid(expenses(), e.id) ?: return
        save(transition.updatedCurrentMonthExpenses)
        removeFutureArrears(e.id)
        val nextInstallment = transition.nextMonthInstallment
        val c = Calendar.getInstance().apply { set(year, month - 1, 1); add(Calendar.MONTH, 1) }
        val nextMonth = c.get(Calendar.MONTH) + 1; val nextYear = c.get(Calendar.YEAR)
        val next = expenses(nextMonth, nextYear)
        if (nextInstallment != null && next.none { it.seriesId == nextInstallment.seriesId && it.installmentNumber == nextInstallment.installmentNumber && !it.isPaid }) next.add(nextInstallment)
        if (nextInstallment != null) {
            save(next, nextMonth, nextYear)
        }
        toast(if (nextInstallment != null) "Parcela ${e.installmentNumber} paga. A próxima foi lançada no mês seguinte." else "Despesa marcada como paga. O registro foi mantido no histórico.")
        render()
    }

    private data class BackupData(
        val months: Map<String, List<Expense>>,
        val users: List<String>,
        val categories: List<String>
    )

    private fun chooseDriveBackup() {
        AlertDialog.Builder(this).setTitle("Arquivo de backup e sincronização")
            .setItems(arrayOf("Selecionar JSON existente", "Criar novo JSON")) { _, choice ->
                val action = if (choice == 0) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT
                val intent = Intent(action).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "application/json"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    if (choice == 1) putExtra(Intent.EXTRA_TITLE, "financas-familia-backup.json")
                }
                startActivityForResult(intent, if (choice == 0) REQUEST_LINK_BACKUP else REQUEST_CREATE_BACKUP)
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun importBackup() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/json"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        AlertDialog.Builder(this).setTitle("Importar arquivo JSON")
            .setMessage("O arquivo será mesclado com os dados deste aparelho. Deseja também defini-lo como arquivo permanente de backup e sincronização?")
            .setNegativeButton("Importar somente") { _, _ -> startActivityForResult(intent, REQUEST_IMPORT_BACKUP) }
            .setPositiveButton("Importar e vincular") { _, _ -> startActivityForResult(intent, REQUEST_LINK_BACKUP) }
            .setNeutralButton("Cancelar", null).show()
    }

    private fun exportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "financas-familia-backup-${key()}.json")
        }
        startActivityForResult(intent, REQUEST_EXPORT_BACKUP)
    }

    private fun backupJson(): JSONObject {
        val backup = JSONObject().put("schemaVersion", FinanceMath.CURRENT_BACKUP_SCHEMA)
        prefs.all.forEach { (k, v) -> if ((monthKeyPattern.matches(k) || k == extraUsersPreference || k == categoriesPreference) && v is String) backup.put(k, v) }
        return backup
    }

    private fun readBackup(text: String): BackupData {
        val root = JSONObject(text)
        val rootKeys = mutableSetOf<String>()
        val keyIterator = root.keys()
        while (keyIterator.hasNext()) rootKeys.add(keyIterator.next())
        if (!FinanceMath.hasRecognizedBackupKeys(rootKeys)) {
            throw IllegalArgumentException("O arquivo JSON não contém dados reconhecidos de backup.")
        }
        val schemaValue = root.opt("schemaVersion")
        val schemaVersion = when {
            !root.has("schemaVersion") || root.isNull("schemaVersion") -> null
            schemaValue is Number && schemaValue.toDouble().isFinite() &&
                schemaValue.toDouble() % 1.0 == 0.0 &&
                schemaValue.toDouble() in Int.MIN_VALUE.toDouble()..Int.MAX_VALUE.toDouble() -> schemaValue.toInt()
            else -> throw IllegalArgumentException("Versão do backup inválida")
        }
        if (!FinanceMath.isSupportedBackupSchema(schemaVersion)) {
            throw IllegalArgumentException("Este backup usa uma versão mais recente ou incompatível (v$schemaVersion). Atualize o aplicativo antes de importar.")
        }
        val months = linkedMapOf<String, List<Expense>>()
        val keys = root.keys()
        while (keys.hasNext()) {
            val monthKey = keys.next()
            if (!monthKeyPattern.matches(monthKey)) continue
            val raw = root.opt(monthKey)
            val array = when (raw) {
                is String -> JSONArray(raw)
                is JSONArray -> raw
                else -> throw IllegalArgumentException("Formato de mês inválido")
            }
            val m = monthKey.substring(5, 7).toInt()
            val y = monthKey.substring(0, 4).toInt()
            val rows = (0 until array.length()).mapNotNull { index ->
                runCatching {
                    val o = array.getJSONObject(index)
                    val id = o.getString("id")
                    val amount = o.getLong("amount")
                    val remaining = o.optInt("remaining", 1)
                    val installment = o.optLong("installmentAmount", amount)
                    Expense(
                        id = id, seriesId = o.optString("seriesId", id), title = o.getString("title"), amount = amount,
                        kind = o.optString("kind", "Compartilhada"), payer = o.optString("payer", "Rodolpho"),
                        debtor = o.optString("debtor"), category = o.optString("category"),
                        installmentAmount = installment, remaining = remaining,
                        totalAmount = o.optLong("totalAmount", installment * remaining),
                        installmentNumber = o.optInt("installmentNumber", 1), totalInstallments = o.optInt("totalInstallments", remaining),
                        isPaid = o.optBoolean("isPaid", false), isArrears = o.optBoolean("isArrears", false),
                        purchaseDate = o.optString("purchaseDate", "${y}-${m.toString().padStart(2, '0')}-01"),
                        isRecurring = o.optBoolean("isRecurring", false)
                    )
                }.getOrNull()
            }
            if (rows.size != array.length()) throw IllegalArgumentException("Há despesa inválida no arquivo")
            months[monthKey] = rows
        }
        fun strings(name: String) = when (val raw = root.opt(name)) {
            is String -> JSONArray(raw).let { array -> (0 until array.length()).map { array.optString(it) }.filter(String::isNotBlank) }
            is JSONArray -> (0 until raw.length()).map { raw.optString(it) }.filter(String::isNotBlank)
            null -> emptyList()
            else -> throw IllegalArgumentException("Lista '$name' inválida")
        }
        return BackupData(months, strings(extraUsersPreference), strings(categoriesPreference))
    }

    private fun localBackupData(): BackupData {
        val months = linkedMapOf<String, List<Expense>>()
        prefs.all.keys.filter { monthKeyPattern.matches(it) }.sorted().forEach { monthKey ->
            val m = monthKey.substring(5, 7).toInt(); val y = monthKey.substring(0, 4).toInt()
            months[monthKey] = expenses(m, y)
        }
        return BackupData(months, additionalUsers(), categories())
    }

    private fun syncBackup(uri: Uri, writeBack: Boolean, onSuccess: (() -> Unit)? = null) {
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                ?: throw IllegalStateException("O Android não conseguiu abrir o arquivo selecionado.")
            val fileData = readBackup(raw)
            val appData = localBackupData()
            val initial = FinanceMath.mergeBackupMonths(appData.months, fileData.months)
            val choices = mutableMapOf<String, BackupConflictChoice>()
            fun resolveAt(index: Int) {
                if (index >= initial.conflicts.size) {
                    val merged = FinanceMath.mergeBackupMonths(appData.months, fileData.months, choices)
                    merged.months.forEach { (monthKey, expenses) ->
                        val m = monthKey.substring(5, 7).toInt()
                        val y = monthKey.substring(0, 4).toInt()
                        save(expenses, m, y, updateBackup = false)
                    }
                    val users = (appData.users + fileData.users).distinctBy { it.lowercase(Locale.ROOT) }
                    val cats = (appData.categories + fileData.categories).distinctBy { it.lowercase(Locale.ROOT) }
                    prefs.edit()
                        .putString(extraUsersPreference, JSONArray().apply { users.forEach { put(it) } }.toString())
                        .putString(categoriesPreference, JSONArray().apply { cats.forEach { put(it) } }.toString())
                        .apply()
                    if (writeBack) {
                        writeBackupToDrive(uri, showToast = true) { success ->
                            if (success) onSuccess?.invoke()
                            else toast("Os dados foram importados, mas o arquivo não pôde ser atualizado. Ele não foi vinculado como backup.")
                        }
                    } else {
                        onSuccess?.invoke()
                    }
                    toast(if (initial.conflicts.isEmpty()) "Importação/sincronização concluída. Dados mesclados." else "Sincronização concluída com as escolhas de conflito.")
                    render()
                    return
                }
                val conflict = initial.conflicts[index]
                fun describe(row: Expense): String =
                    "${row.title} · ${money(row.amount)} · categoria: ${row.category.ifBlank { "Sem categoria" }} · ${if (row.isPaid) "Pago" else "Pendente"} · ${if (row.isRecurring) "Recorrente" else "Não recorrente"}"
                val appVersion = if (conflict.appExists) "No app: ${describe(conflict.appExpense)}" else "No app: registro removido"
                val fileVersion = if (conflict.fileExists) "No arquivo: ${describe(conflict.fileExpense)}" else "No arquivo: registro removido"
                val changeType = when {
                    !conflict.appExists -> "Registro existe somente no arquivo"
                    !conflict.fileExists -> "Registro existe somente no app"
                    else -> "Registro alterado nos dois locais"
                }
                AlertDialog.Builder(this).setTitle("Diferença encontrada na sincronização")
                    .setMessage("${conflict.appExpense.title}\n$changeType\n\n$appVersion\n$fileVersion\n\nQual versão deseja manter?")
                    .setPositiveButton(if (conflict.appExists) "Manter app" else "Manter exclusão do app") { _, _ -> choices[conflict.key] = BackupConflictChoice.APP; resolveAt(index + 1) }
                    .setNegativeButton(if (conflict.fileExists) "Usar arquivo" else "Manter exclusão do arquivo") { _, _ -> choices[conflict.key] = BackupConflictChoice.FILE; resolveAt(index + 1) }
                    .setNeutralButton("Cancelar sincronização", null).show()
            }
            if (initial.conflicts.isEmpty()) {
                resolveAt(0)
            } else {
                AlertDialog.Builder(this)
                    .setTitle("Foram encontradas ${initial.conflicts.size} diferenças")
                    .setMessage(
                        "Você pode aplicar todas as alterações do arquivo JSON de uma vez ou revisar cada diferença.\n\n" +
                            "Ao aceitar todas, o arquivo será tratado como a versão principal: alterações locais conflitantes serão substituídas e registros removidos do arquivo também serão removidos do app."
                    )
                    .setPositiveButton("Aceitar TODAS do arquivo") { _, _ ->
                        initial.conflicts.forEach { choices[it.key] = BackupConflictChoice.FILE }
                        resolveAt(initial.conflicts.size)
                    }
                    .setNegativeButton("Revisar uma a uma") { _, _ -> resolveAt(0) }
                    .setNeutralButton("Cancelar sincronização", null)
                    .show()
            }
        } catch (e: SecurityException) {
            toast("Sem permissão para ler o JSON. Selecione novamente o arquivo e conceda acesso.")
        } catch (e: org.json.JSONException) {
            toast("O arquivo selecionado não é um JSON válido ou está corrompido. Nenhum dado local foi alterado.")
        } catch (e: Exception) {
            toast("Falha ao importar/sincronizar: ${e.message ?: "erro desconhecido"}. Nenhum dado local foi alterado.")
        }
    }

    @Deprecated("Android document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        try {
            when (requestCode) {
                REQUEST_LINK_BACKUP -> {
                    val access = persistUriPermission(data)
                    if (!access.canRead) throw SecurityException("O seletor não concedeu leitura persistente.")
                    if (!access.canWrite) throw SecurityException("O seletor concedeu somente leitura. Escolha um arquivo/local com permissão de gravação.")
                    syncBackup(uri, writeBack = true) {
                        val old = prefs.getString(driveBackupPreference, null)
                        prefs.edit().putString(driveBackupPreference, uri.toString()).apply()
                        if (old != null && old != uri.toString()) runCatching { releaseUriPermission(Uri.parse(old)) }
                        render()
                    }
                }
                REQUEST_CREATE_BACKUP -> {
                    val access = persistUriPermission(data)
                    if (!access.canRead || !access.canWrite) throw SecurityException("Não foi possível obter permissão permanente de leitura e gravação.")
                    val old = prefs.getString(driveBackupPreference, null)
                    writeBackupToDrive(uri, showToast = true) { success ->
                        if (success) {
                            prefs.edit().putString(driveBackupPreference, uri.toString()).apply()
                            if (old != null && old != uri.toString()) runCatching { releaseUriPermission(Uri.parse(old)) }
                            render()
                        }
                    }
                }
                REQUEST_IMPORT_BACKUP -> syncBackup(uri, writeBack = false)
                REQUEST_EXPORT_BACKUP -> {
                    val payload = backupJson().toString(2)
                    contentResolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(payload) }
                        ?: error("Não foi possível gravar o JSON")
                    toast("Backup JSON exportado.")
                }
                REQUEST_SAVE_REPORT -> {
                    val bytes = pendingReport ?: error("Relatório não encontrado")
                    contentResolver.openOutputStream(uri, "w")?.use { it.write(bytes) } ?: error("Não foi possível gravar o PDF")
                    pendingReport = null
                    toast("Relatório PDF salvo.")
                }
                REQUEST_SAVE_CSV -> {
                    val csv = pendingCsv ?: error("Exportação CSV não encontrada")
                    contentResolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(csv) }
                        ?: error("Não foi possível gravar o CSV")
                    pendingCsv = null
                    toast("Planilha CSV exportada.")
                }
            }
        } catch (e: Exception) {
            toast("Não foi possível concluir a operação: ${e.message ?: "verifique as permissões do arquivo"}.")
        }
    }

    private data class UriAccess(val canRead: Boolean, val canWrite: Boolean)

    private fun persistUriPermission(data: Intent): UriAccess {
        val uri = data.data ?: return UriAccess(false, false)
        val offeredFlags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        if (offeredFlags != 0) runCatching { contentResolver.takePersistableUriPermission(uri, offeredFlags) }
        val persisted = contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri }
        return UriAccess(persisted?.isReadPermission == true, persisted?.isWritePermission == true)
    }

    private fun releaseUriPermission(uri: Uri) {
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    private fun writeBackupToDrive(uri: Uri, showToast: Boolean, onComplete: ((Boolean) -> Unit)? = null) {
        val payload = backupJson().toString(2)
        backupExecutor.execute {
            val result = runCatching {
                val output = contentResolver.openOutputStream(uri, "rwt") ?: error("Não foi possível abrir o arquivo para gravação")
                output.use { stream -> OutputStreamWriter(stream, Charsets.UTF_8).use { it.write(payload); it.flush() } }
            }
            if (showToast || result.isFailure || onComplete != null) runOnUiThread {
                if (showToast || result.isFailure) {
                    toast(if (result.isSuccess) "Backup de sincronização atualizado." else "Falha ao atualizar o backup: ${result.exceptionOrNull()?.message ?: "sem permissão de gravação"}.")
                }
                onComplete?.invoke(result.isSuccess)
            }
        }
    }

    private fun reportFilterFileSuffix(): String =
        if (selectedUserFilter.equals("Todos", true)) "todos"
        else selectedUserFilter.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

    private fun showReportOptions() {
        AlertDialog.Builder(this).setTitle("Relatórios de ${key()} · $selectedUserFilter")
            .setItems(arrayOf("Salvar PDF no celular ou Drive", "Compartilhar PDF", "Exportar planilha CSV (Excel)")) { _, choice ->
                when (choice) {
                    0 -> saveReport()
                    1 -> shareReport()
                    2 -> saveCsvReport()
                }
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun saveCsvReport() {
        val filtered = FinanceMath.filterExpensesByUser(expenses(), selectedUserFilter)
        pendingCsv = FinanceMath.expensesCsv(key(), filtered)
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "despesas-${key()}-${reportFilterFileSuffix()}.csv")
        }
        startActivityForResult(intent, REQUEST_SAVE_CSV)
    }
    private fun reportPdf(): ByteArray {
        // Export the same filtered projection shown on screen.
        val expenseRows = FinanceMath.filterExpensesByUser(expenses(), selectedUserFilter)
        val groupedRows = FinanceMath.groupExpensesByUser(expenseRows).map { group -> group to FinanceMath.reportRows(group.expenses) }
        val totals = FinanceMath.debtTotals(expenseRows)
        val pageWidth = 595
        val pageHeight = 842
        val margin = 34f
        val right = pageWidth - margin
        val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = green; textSize = 18f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val sectionPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = ink; textSize = 9f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        }
        val bodyPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(43, 55, 48); textSize = 8.5f }
        val smallPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(92, 105, 97); textSize = 7.5f }
        val whitePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 8f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val doc = PdfDocument()
        var pageNumber = 0
        var page: PdfDocument.Page? = null
        var y = 0f
        val rowHeight = 33f
        val colDate = margin
        val colDescription = margin + 60f
        val colCategory = margin + 236f
        val colPayer = margin + 326f
        val colValue = margin + 418f
        val colStatus = margin + 483f

        fun fitText(text: String, paint: android.graphics.Paint, maxWidth: Float): String {
            if (paint.measureText(text) <= maxWidth) return text
            var result = text
            while (result.isNotEmpty() && paint.measureText(result + "…") > maxWidth) result = result.dropLast(1)
            return result + "…"
        }

        fun drawHeader(current: PdfDocument.Page, continuation: Boolean) {
            val canvasPage = current.canvas
            if (!continuation) {
                canvasPage.drawText("FINANÇAS DA FAMÍLIA · ${key()}", margin, y, titlePaint)
                y += 25f
                canvasPage.drawText("Relatório mensal detalhado · Usuário: $selectedUserFilter", margin, y, smallPaint)
                y += 18f
                val paid = expenseRows.filter { it.isPaid }.sumOf { it.amount }
                val open = expenseRows.filterNot { it.isPaid }.sumOf { it.amount }
                canvasPage.drawText("Registros: ${expenseRows.size}     Pago: ${money(paid)}     Em aberto: ${money(open)}", margin, y, sectionPaint)
                y += 15f
                canvasPage.drawText("Anny deve: ${money(totals.annyOwes)}     Rodolpho deve: ${money(totals.rodolphoOwes)}", margin, y, bodyPaint)
                y += 13f
                val settlement = if (totals.settlementPayer == null) "Acerto líquido: sem diferença" else "Acerto líquido: ${totals.settlementPayer} paga ${totals.settlementReceiver}: ${money(totals.settlementAmount)}"
                canvasPage.drawText(settlement, margin, y, sectionPaint)
                y += 13f
                totals.thirdPartiesOwe.forEach { (name, amount) ->
                    canvasPage.drawText("Terceiro · $name deve: ${money(amount)}", margin, y, bodyPaint)
                    y += 11f
                }
                canvasPage.drawText("TOTAL DEVIDO / A PAGAR: ${money(totals.annyOwes + totals.rodolphoOwes + totals.thirdPartiesOwe.values.sum())}", margin, y, sectionPaint)
                y += 16f
                val topCategories = FinanceMath.categoryTotals(expenseRows).take(5)
                if (topCategories.isNotEmpty()) {
                    canvasPage.drawText("MAIORES GASTOS POR CATEGORIA", margin, y, sectionPaint)
                    y += 13f
                    val maxCategory = topCategories.maxOf { it.second }.coerceAtLeast(1L)
                    val barX = margin + 145f
                    val maxBarWidth = 230f
                    val barBackground = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(229, 236, 232) }
                    val barFill = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = green }
                    topCategories.forEach { (name, amount) ->
                        canvasPage.drawText(fitText(name, smallPaint, 135f), margin, y + 7f, smallPaint)
                        val barWidth = maxBarWidth * amount.toFloat() / maxCategory.toFloat()
                        canvasPage.drawRect(barX, y, barX + maxBarWidth, y + 9f, barBackground)
                        canvasPage.drawRect(barX, y, barX + barWidth, y + 9f, barFill)
                        val percent = (amount * 100.0 / expenseRows.sumOf { it.amount.coerceAtLeast(0) }.coerceAtLeast(1L)).toInt()
                        canvasPage.drawText("${money(amount)} · $percent%", barX + maxBarWidth + 7f, y + 7f, smallPaint)
                        y += 14f
                    }
                    y += 5f
                }
            } else {
                canvasPage.drawText("FINANÇAS DA FAMÍLIA · ${key()} (continuação)", margin, y, sectionPaint)
                y += 17f
            }
            val headerRect = android.graphics.RectF(margin, y - 10f, right, y + 12f)
            val headerFill = android.graphics.Paint().apply { color = green }
            canvasPage.drawRect(headerRect, headerFill)
            canvasPage.drawText("DATA", colDate + 4f, y + 4f, whitePaint)
            canvasPage.drawText("DESCRIÇÃO / DETALHES", colDescription + 4f, y + 4f, whitePaint)
            canvasPage.drawText("CATEGORIA / PARC.", colCategory + 4f, y + 4f, whitePaint)
            canvasPage.drawText("PAGO POR", colPayer + 4f, y + 4f, whitePaint)
            canvasPage.drawText("VALOR", colValue + 6f, y + 4f, whitePaint)
            canvasPage.drawText("STATUS", colStatus + 2f, y + 4f, whitePaint)
            y += 18f
        }

        fun newPage(continuation: Boolean) {
            if (page != null) doc.finishPage(page!!)
            pageNumber++
            page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            y = margin + 9f
            drawHeader(page!!, continuation)
        }

        newPage(false)
        val allRows = groupedRows.sumOf { it.second.size }
        groupedRows.forEach { (group, rows) ->
            if (y + 16f + rowHeight > pageHeight - margin) newPage(true)
            fun drawGroupHeading() {
                val headingPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    color = green
                    textSize = 8.5f
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                page!!.canvas.drawText(fitText(group.title, headingPaint, 390f), margin + 3f, y + 1f, headingPaint)
                val totalText = money(group.totalCents)
                page!!.canvas.drawText(totalText, right - headingPaint.measureText(totalText) - 3f, y + 1f, headingPaint)
                y += 16f
            }
            drawGroupHeading()
            rows.forEachIndexed { index, row ->
                if (y + rowHeight > pageHeight - margin) {
                    newPage(true)
                    drawGroupHeading()
                }
                val canvasPage = page!!.canvas
                val top = y - 10f
                val background = android.graphics.Paint().apply {
                    color = if (index % 2 == 0) Color.rgb(248, 250, 249) else Color.rgb(235, 241, 237)
                }
                canvasPage.drawRect(margin, top, right, top + rowHeight, background)
                val linePaint = android.graphics.Paint().apply { color = Color.rgb(220, 228, 223); strokeWidth = 0.5f }
                canvasPage.drawLine(margin, top + rowHeight, right, top + rowHeight, linePaint)

                canvasPage.drawText(fitText(row.purchaseDate, smallPaint, 54f), colDate + 4f, y + 1f, smallPaint)
                canvasPage.drawText(fitText(row.description, bodyPaint, 167f), colDescription + 4f, y - 2f, bodyPaint)
                canvasPage.drawText(fitText(row.detail, smallPaint, 167f), colDescription + 4f, y + 10f, smallPaint)
                canvasPage.drawText(fitText(row.category, smallPaint, 80f), colCategory + 4f, y - 2f, smallPaint)
                canvasPage.drawText(fitText(row.installmentLabel, smallPaint, 80f), colCategory + 4f, y + 10f, smallPaint)
                canvasPage.drawText(fitText(row.payer, smallPaint, 80f), colPayer + 4f, y + 1f, smallPaint)
                val amountText = money(row.amountCents)
                val amountPaint = android.graphics.Paint(bodyPaint).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
                canvasPage.drawText(amountText, colValue + 60f - amountPaint.measureText(amountText), y + 1f, amountPaint)
                val statusPaint = android.graphics.Paint(smallPaint).apply {
                    color = when (row.status) { "PAGO" -> green; "ATRASO" -> Color.rgb(185, 28, 28); else -> Color.rgb(150, 95, 20) }
                    typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                }
                canvasPage.drawText(fitText(row.status, statusPaint, 47f), colStatus + 2f, y + 1f, statusPaint)
                y += rowHeight
            }
        }
        if (allRows == 0) page!!.canvas.drawText("Nenhuma despesa registrada neste mês.", margin, y + 5f, bodyPaint)
        doc.finishPage(page!!)
        val out = ByteArrayOutputStream()
        doc.writeTo(out)
        doc.close()
        return out.toByteArray()
    }

    private fun saveReport() {
        pendingReport = reportPdf()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, "relatorio-despesas-${key()}-${reportFilterFileSuffix()}.pdf")
        }
        startActivityForResult(intent, REQUEST_SAVE_REPORT)
    }

    private fun shareReport() {
        val reportFile = File(cacheDir, "relatorio-despesas-${key()}-${reportFilterFileSuffix()}.pdf")
        reportFile.parentFile?.mkdirs()
        val pdfBytes = reportPdf()
        check(pdfBytes.isNotEmpty()) { "O relatório PDF foi gerado vazio." }
        reportFile.writeBytes(pdfBytes)
        check(reportFile.isFile && reportFile.length() > 0L) { "Não foi possível preparar o arquivo PDF para compartilhamento." }

        val uri = Uri.Builder()
            .scheme("content")
            .authority("${packageName}.reports")
            .appendPath("report")
            .appendPath(reportFile.name)
            .build()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Relatório de despesas ${key()}")
            clipData = ClipData.newUri(contentResolver, reportFile.name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "Compartilhar relatório PDF").apply {
            clipData = send.clipData
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(chooser)
    }
}
