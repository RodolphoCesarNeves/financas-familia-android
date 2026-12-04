package com.rodolpho.despesasfamilia

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.Intent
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
    private lateinit var content: LinearLayout
    private var pendingReport: ByteArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureRolloverThrough(month, year)
        render()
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
            if (source.any { !it.isPaid }) {
                val next = expenses(nextMonth, nextYear)
                val rolled = FinanceMath.carryForwardUnpaid(source, next)
                if (rolled != next) save(rolled, nextMonth, nextYear)
            }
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
                    seriesId = o.optString("seriesId", o.getString("id"))
                )
            } catch (_: Exception) { null }
        }.toMutableList()
    }

    private fun save(list: List<Expense>, m: Int = month, y: Int = year, updateBackup: Boolean = false) {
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
        .put("isArrears", e.isArrears).put("purchaseDate", e.purchaseDate)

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

        val list = expenses()
        val totals = FinanceMath.debtTotals(list)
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
        content.addView(summary, cardParams())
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
        var purchaseDate = LocalDate.now()
        val dateButton = Button(this).apply {
            text = "📅  Data da compra: ${FinanceMath.formatPurchaseDate(purchaseDate.toString())}"
            styleButton(this, Color.rgb(239, 246, 255), Color.rgb(30, 64, 175))
            setOnClickListener { showDatePicker(purchaseDate) { chosen -> purchaseDate = chosen; text = "📅  Data da compra: ${FinanceMath.formatPurchaseDate(chosen.toString())}" } }
        }
        listOf(titleInput, amountInput, dateButton, kind, payer, debtorRow, category, parts).forEach { field ->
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
            val amountPer = FinanceMath.installmentAmount(amount, count, 1)
            val uniqueTitle = FinanceMath.duplicateSafeTitle(title, current.map { it.title })
            current.add(Expense(title = uniqueTitle, amount = amountPer, kind = type, payer = if (payer.selectedItemPosition == 0) "Rodolpho" else "Anny", debtor = if (pos == 2) if (who.equals("anny", true)) "Anny" else "Rodolpho" else if (pos == 3) who else "", category = categoryName, installmentAmount = amountPer, remaining = count, totalAmount = amount, installmentNumber = 1, totalInstallments = count, purchaseDate = purchaseDate.toString()))
            save(current); render()
        }
        content.addView(add, cardParams())

        val entriesHeading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(2), dp(4), 0, dp(8)) }
        entriesHeading.addView(label("🧾", 19f)); entriesHeading.addView(label("  Despesas do mês", 18f, ink, true))
        content.addView(entriesHeading)
        if (list.isEmpty()) {
            val empty = TextView(this).apply { text = "Ainda não há despesas neste mês.\nAdicione um lançamento acima para começar."; textSize = 14f; setTextColor(muted); gravity = Gravity.CENTER; setPadding(dp(18), dp(22), dp(18), dp(22)); background = rounded(Color.WHITE, 18) }
            content.addView(empty, cardParams())
        }
        list.forEach { e ->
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
            val delete = Button(this).apply { text = "Excluir"; styleButton(this, redLight, red); setOnClickListener { AlertDialog.Builder(this@MainActivity).setMessage("Excluir ${e.title} e os lançamentos relacionados?").setNegativeButton("Cancelar", null).setPositiveButton("Excluir") { _, _ -> deleteExpenseEverywhere(e.seriesId); render() }.show() } }
            val paid = Button(this).apply {
                text = if (e.isPaid) "PAGO ✓" else "✓ Pagar"
                styleButton(this, if (e.isPaid) Color.rgb(187, 247, 208) else green, if (e.isPaid) green else Color.WHITE)
                isEnabled = !e.isPaid
                setOnClickListener { markPaid(e) }
            }
            actions.addView(edit, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            actions.addView(delete, LinearLayout.LayoutParams(0, -2, 0.8f).apply { marginStart = dp(4) })
            actions.addView(paid, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            card.addView(actions)
            content.addView(card, cardParams())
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
        val parts = EditText(this).apply { setText(expense.totalInstallments.toString()); hint = "Número total de parcelas"; inputType = 2; isSingleLine = true; styleField(this) }
        val date = runCatching { LocalDate.parse(expense.purchaseDate) }.getOrDefault(LocalDate.now())
        var newDate = date
        val dateButton = Button(this).apply {
            text = "📅 ${FinanceMath.formatPurchaseDate(newDate.toString())}"
            styleButton(this, Color.rgb(239, 246, 255), Color.rgb(30, 64, 175))
            setOnClickListener { showDatePicker(newDate) { chosen -> newDate = chosen; text = "📅 ${FinanceMath.formatPurchaseDate(chosen.toString())}" } }
        }
        listOf(title, amount, parts, dateButton).forEach { box.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }) }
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
                editExpenseSeries(expense, newTitle, total, count, newDate.toString())
            }.show()
    }

    private fun editExpenseSeries(expense: Expense, title: String, totalCents: Long, count: Int, purchaseDate: String) {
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
                        row.copy(title = title, totalAmount = totalCents, amount = installmentValue, installmentAmount = installmentValue, totalInstallments = count, remaining = 0, purchaseDate = purchaseDate)
                    } else row
                }
            } else {
                val clipped = rows.filterNot { it.seriesId == expense.seriesId && !it.isPaid && it.installmentNumber > count }
                val target = clipped.firstOrNull { it.seriesId == expense.seriesId && !it.isPaid && it.installmentNumber >= expense.installmentNumber }
                if (target == null) clipped else FinanceMath.editInstallmentSeries(clipped, target.id, title, totalCents, count)
                    ?.map { row -> if (row.seriesId == expense.seriesId && !row.isPaid && row.installmentNumber >= expense.installmentNumber) row.copy(purchaseDate = purchaseDate) else row }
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

    private fun deleteExpenseEverywhere(seriesId: String) {
        prefs.all.keys.filter { monthKeyPattern.matches(it) }.forEach { savedKey ->
            val savedYear = savedKey.substring(0, 4).toIntOrNull() ?: return@forEach
            val savedMonth = savedKey.substring(5, 7).toIntOrNull() ?: return@forEach
            val rows = expenses(savedMonth, savedYear)
            val remainingRows = rows.filterNot { it.seriesId == seriesId }
            if (remainingRows.size != rows.size) save(remainingRows, savedMonth, savedYear)
        }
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
        AlertDialog.Builder(this).setTitle("Vincular backup")
            .setItems(arrayOf("Selecionar arquivo JSON existente", "Criar novo arquivo JSON")) { _, choice ->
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
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent, REQUEST_IMPORT_BACKUP)
    }

    private fun exportBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "financas-familia-backup-${key()}.json")
        }
        startActivityForResult(intent, REQUEST_EXPORT_BACKUP)
    }

    private fun backupJson(): JSONObject {
        val backup = JSONObject().put("schemaVersion", 2)
        prefs.all.forEach { (k, v) -> if ((monthKeyPattern.matches(k) || k == extraUsersPreference || k == categoriesPreference) && v is String) backup.put(k, v) }
        return backup
    }

    private fun readBackup(text: String): BackupData {
        val root = JSONObject(text)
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
                        purchaseDate = o.optString("purchaseDate", "${y}-${m.toString().padStart(2, '0')}-01")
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

    private fun syncBackup(uri: Uri, writeBack: Boolean) {
        try {
            val raw = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: error("Arquivo vazio")
            val fileData = readBackup(raw)
            val appData = localBackupData()
            val initial = FinanceMath.mergeBackupMonths(appData.months, fileData.months)
            val choices = mutableMapOf<String, BackupConflictChoice>()
            fun resolveAt(index: Int) {
                if (index >= initial.conflicts.size) {
                    val merged = FinanceMath.mergeBackupMonths(appData.months, fileData.months, choices)
                    merged.months.forEach { (monthKey, expenses) ->
                        val m = monthKey.substring(5, 7).toInt(); val y = monthKey.substring(0, 4).toInt()
                        save(expenses, m, y)
                    }
                    val users = (appData.users + fileData.users).distinctBy { it.lowercase(Locale.ROOT) }
                    val cats = (appData.categories + fileData.categories).distinctBy { it.lowercase(Locale.ROOT) }
                    prefs.edit().putString(extraUsersPreference, JSONArray().apply { users.forEach { put(it) } }.toString())
                        .putString(categoriesPreference, JSONArray().apply { cats.forEach { put(it) } }.toString()).apply()
                    if (writeBack) writeBackupToDrive(uri, showToast = false)
                    toast(if (initial.conflicts.isEmpty()) "Sincronização concluída. As despesas dos dois locais foram mescladas." else "Sincronização concluída com as escolhas de conflito selecionadas.")
                    render()
                    return
                }
                val conflict = initial.conflicts[index]
                AlertDialog.Builder(this).setTitle("Despesa alterada nos dois locais")
                    .setMessage("${conflict.appExpense.title}\n\nNo app: ${money(conflict.appExpense.amount)}\nNo arquivo: ${money(conflict.fileExpense.amount)}\n\nQual versão deseja manter?")
                    .setPositiveButton("Manter app") { _, _ -> choices[conflict.key] = BackupConflictChoice.APP; resolveAt(index + 1) }
                    .setNegativeButton("Usar arquivo") { _, _ -> choices[conflict.key] = BackupConflictChoice.FILE; resolveAt(index + 1) }
                    .setNeutralButton("Cancelar sincronização", null).show()
            }
            resolveAt(0)
        } catch (_: Exception) {
            toast("Não foi possível ler o backup JSON. Nenhum dado local foi alterado.")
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
                    val persistent = persistUriPermission(data)
                    val old = prefs.getString(driveBackupPreference, null)
                    if (persistent) {
                        if (old != null && old != uri.toString()) runCatching { releaseUriPermission(Uri.parse(old)) }
                        prefs.edit().putString(driveBackupPreference, uri.toString()).apply()
                        render()
                    }
                    syncBackup(uri, writeBack = persistent)
                    if (!persistent) toast("Acesso temporário ao arquivo; use Sincronizar enquanto o arquivo estiver selecionado.")
                }
                REQUEST_CREATE_BACKUP -> {
                    val persistent = persistUriPermission(data)
                    val old = prefs.getString(driveBackupPreference, null)
                    if (persistent) {
                        if (old != null && old != uri.toString()) runCatching { releaseUriPermission(Uri.parse(old)) }
                        prefs.edit().putString(driveBackupPreference, uri.toString()).apply()
                    }
                    render()
                    writeBackupToDrive(uri, showToast = true)
                    if (!persistent) toast("Backup exportado uma vez. O Android não autorizou manter o vínculo contínuo.")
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
            }
        } catch (_: Exception) { toast("Não foi possível acessar o arquivo escolhido.") }
    }

    private fun persistUriPermission(data: Intent): Boolean {
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val canRead = flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0
        val canWrite = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        return canRead && canWrite && runCatching { contentResolver.takePersistableUriPermission(data.data!!, flags); true }.getOrDefault(false)
    }

    private fun releaseUriPermission(uri: Uri) {
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    private fun writeBackupToDrive(uri: Uri, showToast: Boolean) {
        val payload = backupJson().toString(2)
        backupExecutor.execute {
            val result = runCatching {
                val output = contentResolver.openOutputStream(uri, "w") ?: error("Não foi possível abrir o arquivo")
                output.use { stream -> OutputStreamWriter(stream, Charsets.UTF_8).use { it.write(payload) } }
            }
            if (showToast || result.isFailure) runOnUiThread {
                toast(if (result.isSuccess) "Backup no Drive atualizado." else "Não foi possível atualizar o Drive. Os dados locais foram mantidos.")
            }
        }
    }

    private fun showReportOptions() {
        AlertDialog.Builder(this).setTitle("Relatório de ${key()}")
            .setItems(arrayOf("Salvar PDF no celular ou Drive", "Compartilhar PDF")) { _, choice ->
                if (choice == 0) saveReport() else shareReport()
            }.setNegativeButton("Cancelar", null).show()
    }

    private fun reportPdf(): ByteArray {
        val rows = expenses()
        val totals = FinanceMath.debtTotals(rows)
        val pageWidth = 595
        val pageHeight = 842
        val margin = 42f
        val body = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(29, 45, 38); textSize = 11f }
        val titlePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = green; textSize = 19f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val bold = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 11f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
        val lines = mutableListOf<Pair<String, android.graphics.Paint>>()
        lines.add("FINANÇAS DA FAMÍLIA · ${key()}" to titlePaint)
        lines.add("Registros: ${rows.size} · Pago: ${money(rows.filter { it.isPaid }.sumOf { it.amount })} · Em aberto: ${money(rows.filterNot { it.isPaid }.sumOf { it.amount })}" to bold)
        lines.add("Anny deve ${money(totals.annyOwes)} · Rodolpho deve ${money(totals.rodolphoOwes)}" to body)
        lines.add((if (totals.settlementPayer == null) "Despesas iguais" else "${totals.settlementPayer} paga ${totals.settlementReceiver}: ${money(totals.settlementAmount)}") to bold)
        totals.thirdPartiesOwe.forEach { (name, amount) -> lines.add("$name deve: ${money(amount)}" to body) }
        val openDebt = totals.annyOwes + totals.rodolphoOwes + totals.thirdPartiesOwe.values.sum()
        lines.add("TOTAL DEVIDO / A PAGAR: ${money(openDebt)}" to bold)
        lines.add("" to body)
        rows.forEach { e ->
            val part = if (e.totalInstallments > 1) " · ${e.installmentNumber}/${e.totalInstallments}" else " · à vista"
            val state = if (e.isPaid) "PAGO" else "EM ABERTO"
            lines.add("${e.title} · ${money(e.amount)} · ${FinanceMath.formatPurchaseDate(e.purchaseDate)}$part · $state" to if (e.isPaid) bold else body)
            val detail = if (e.kind == "Terceiro") "Deve: ${e.debtor}" else "${e.kind} · ${e.category.ifBlank { "Sem categoria" }} · Pago por ${e.payer}"
            lines.add("   $detail${if (e.isArrears) " · EM ATRASO" else ""}" to body)
        }
        val doc = PdfDocument()
        var pageNumber = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
        var y = margin
        lines.forEach { (line, paint) ->
            if (line.isEmpty()) { y += 12f; return@forEach }
            var remaining = line
            while (remaining.isNotEmpty()) {
                if (y > pageHeight - margin) {
                    doc.finishPage(page); pageNumber++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
                    y = margin
                }
                val chars = paint.breakText(remaining, true, pageWidth - margin * 2, null).coerceAtLeast(1)
                page.canvas.drawText(remaining.substring(0, chars), margin, y, paint)
                remaining = remaining.substring(chars).trimStart()
                y += if (paint === titlePaint) 30f else 20f
            }
        }
        doc.finishPage(page)
        val out = ByteArrayOutputStream()
        doc.writeTo(out); doc.close()
        return out.toByteArray()
    }

    private fun saveReport() {
        pendingReport = reportPdf()
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/pdf"
            putExtra(Intent.EXTRA_TITLE, "relatorio-despesas-${key()}.pdf")
        }
        startActivityForResult(intent, REQUEST_SAVE_REPORT)
    }

    private fun shareReport() {
        val reportFile = File(cacheDir, "relatorio-despesas-${key()}.pdf")
        reportFile.parentFile?.mkdirs()
        reportFile.writeBytes(reportPdf())
        val uri = Uri.parse("content://${packageName}.reports/report/${reportFile.name}")
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Relatório de despesas ${key()}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Compartilhar relatório PDF"))
    }
}
