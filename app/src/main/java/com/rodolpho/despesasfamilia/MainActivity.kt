package com.rodolpho.despesasfamilia

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.graphics.Color
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.NumberFormat
import java.util.Calendar
import java.util.Locale
import java.io.OutputStreamWriter
import java.util.concurrent.Executors

class MainActivity : Activity() {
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
                    isPaid = o.optBoolean("isPaid", false), isArrears = o.optBoolean("isArrears", false)
                )
            } catch (_: Exception) { null }
        }.toMutableList()
    }

    private fun save(list: List<Expense>, m: Int = month, y: Int = year) {
        val a = JSONArray()
        list.forEach { e -> a.put(JSONObject().put("id", e.id).put("title", e.title).put("amount", e.amount).put("kind", e.kind).put("payer", e.payer).put("debtor", e.debtor).put("category", e.category).put("installmentAmount", e.installmentAmount).put("remaining", e.remaining).put("totalAmount", e.totalAmount).put("installmentNumber", e.installmentNumber).put("totalInstallments", e.totalInstallments).put("isPaid", e.isPaid).put("isArrears", e.isArrears)) }
        prefs.edit().putString(key(m, y), a.toString()).apply()
        prefs.getString(driveBackupPreference, null)?.let { savedUri ->
            runCatching { Uri.parse(savedUri) }.getOrNull()?.let { writeBackupToDrive(it, showToast = false) }
        }
    }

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
        prefs.getString(driveBackupPreference, null)?.let { saved -> runCatching { writeBackupToDrive(Uri.parse(saved), false) } }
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
        prefs.getString(driveBackupPreference, null)?.let { uri -> runCatching { writeBackupToDrive(Uri.parse(uri), false) } }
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

        val driveUri = prefs.getString(driveBackupPreference, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val backupStatus = label(
            if (driveUri == null) "Dados salvos neste celular. Vincule o Drive para manter um backup atualizado."
            else "☁️  Backup no Drive ligado · atualiza ao alterar despesas. Toque para gerenciar.",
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
            text = if (driveUri == null) "Conectar Drive" else "Sincronizar agora"
            styleButton(this, green)
            setOnClickListener { if (driveUri == null) chooseDriveBackup() else writeBackupToDrive(driveUri, showToast = true) }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        backupRow.addView(Button(this).apply { text = "Restaurar backup"; styleButton(this, Color.rgb(225, 237, 231), green); setOnClickListener { restoreFromDrive() } }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(8) })
        content.addView(backupRow, cardParams())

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
        listOf(titleInput, amountInput, kind, payer, debtorRow, category, parts).forEach { field ->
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
            current.add(Expense(title = title, amount = amountPer, kind = type, payer = if (payer.selectedItemPosition == 0) "Rodolpho" else "Anny", debtor = if (pos == 2) if (who.equals("anny", true)) "Anny" else "Rodolpho" else if (pos == 3) who else "", category = categoryName, installmentAmount = amountPer, remaining = count, totalAmount = amount, installmentNumber = 1, totalInstallments = count))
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
            val badgeIcon = FinanceMath.categoryIcon(e.category, e.kind)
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
            val actions = LinearLayout(this).apply { gravity = Gravity.END; orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(5), 0, 0) }
            val value = Button(this).apply { text = "Zerar valor"; styleButton(this, Color.rgb(255, 243, 205), Color.rgb(133, 77, 14)); setOnClickListener { save(expenses().map { if (it.id == e.id) it.copy(amount = 0L) else it }); render() } }
            val delete = Button(this).apply { text = "Apagar"; styleButton(this, redLight, red); setOnClickListener { AlertDialog.Builder(this@MainActivity).setMessage("Apagar ${e.title} e os lançamentos relacionados?").setNegativeButton("Cancelar", null).setPositiveButton("Apagar") { _, _ -> deleteExpenseEverywhere(e.id); render() }.show() } }
            val paid = Button(this).apply {
                text = if (e.isPaid) "PAGO ✓" else "✓ Pagar"
                styleButton(this, if (e.isPaid) Color.rgb(187, 247, 208) else green, if (e.isPaid) green else Color.WHITE)
                isEnabled = !e.isPaid
                setOnClickListener { markPaid(e) }
            }
            actions.addView(value, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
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

    private fun deleteExpenseEverywhere(expenseId: String) {
        prefs.all.keys.filter { monthKeyPattern.matches(it) }.forEach { savedKey ->
            val savedYear = savedKey.substring(0, 4).toIntOrNull() ?: return@forEach
            val savedMonth = savedKey.substring(5, 7).toIntOrNull() ?: return@forEach
            val rows = expenses(savedMonth, savedYear)
            val remainingRows = rows.filterNot { it.id == expenseId }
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
        if (nextInstallment != null) next.add(nextInstallment)
        if (nextInstallment != null) {
            save(next, nextMonth, nextYear)
        }
        toast(if (nextInstallment != null) "Parcela ${e.installmentNumber} paga. A próxima foi lançada no mês seguinte." else "Despesa marcada como paga. O registro foi mantido no histórico.")
        render()
    }

    private fun chooseDriveBackup() {
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "application/json"
            putExtra(Intent.EXTRA_TITLE, "financas-familia-backup.json")
        }
        startActivityForResult(intent, 201)
    }

    private fun restoreFromDrive() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "application/json" }
        startActivityForResult(intent, 202)
    }

    @Deprecated("Android document picker callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data?.data == null) return
        val uri = data.data!!
        try {
            if (requestCode == 201) {
                val persistent = persistUriPermission(data)
                prefs.getString(driveBackupPreference, null)?.let { old -> runCatching { releaseUriPermission(Uri.parse(old)) } }
                if (persistent) prefs.edit().putString(driveBackupPreference, uri.toString()).apply()
                else prefs.edit().remove(driveBackupPreference).apply()
                render()
                writeBackupToDrive(uri, showToast = persistent)
                if (!persistent) toast("O Android não permitiu manter o vínculo. Este backup será salvo só agora.")
            } else if (requestCode == 202) {
                val persistent = persistUriPermission(data)
                AlertDialog.Builder(this).setMessage("Restaurar este backup vai substituir as despesas guardadas neste aparelho. Continuar?")
                    .setNegativeButton("Cancelar", null).setPositiveButton("Restaurar") { _, _ ->
                        try {
                            val backupText = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: error("Arquivo vazio")
                            val backup = JSONObject(backupText)
                            val entries = mutableMapOf<String, String>()
                            val keys = backup.keys()
                            while (keys.hasNext()) {
                                val k = keys.next()
                                val value = backup.opt(k)
                                if ((!monthKeyPattern.matches(k) && k != extraUsersPreference && k != categoriesPreference) || value !is String || !value.trimStart().startsWith("[")) error("Formato de backup inválido")
                                JSONArray(value)
                                entries[k] = value
                            }
                            val editor = prefs.edit()
                            prefs.all.keys.filter { monthKeyPattern.matches(it) }.forEach { editor.remove(it) }
                            editor.remove(extraUsersPreference).remove(categoriesPreference)
                            entries.forEach { (k, v) -> editor.putString(k, v) }
                            val oldUri = prefs.getString(driveBackupPreference, null)
                            if (persistent) editor.putString(driveBackupPreference, uri.toString()) else editor.remove(driveBackupPreference)
                            editor.apply()
                            if (persistent && oldUri != null && oldUri != uri.toString()) runCatching { releaseUriPermission(Uri.parse(oldUri)) }
                            toast(if (persistent) "Backup restaurado. Este arquivo será atualizado ao alterar despesas." else "Backup restaurado. O acesso contínuo ao arquivo não foi autorizado."); render()
                            writeBackupToDrive(uri, showToast = false)
                        } catch (_: Exception) { toast("Não foi possível ler esse backup.") }
                    }.show()
            }
        } catch (_: Exception) { toast("Não foi possível acessar o arquivo escolhido.") }
    }

    private fun persistUriPermission(data: Intent): Boolean {
        val flags = data.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val canWrite = flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION != 0
        return canWrite && runCatching { contentResolver.takePersistableUriPermission(data.data!!, flags); true }.getOrDefault(false)
    }

    private fun releaseUriPermission(uri: Uri) {
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        runCatching { contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    private fun writeBackupToDrive(uri: Uri, showToast: Boolean) {
        val backup = JSONObject()
        prefs.all.forEach { (k, v) -> if ((monthKeyPattern.matches(k) || k == extraUsersPreference || k == categoriesPreference) && v is String) backup.put(k, v) }
        val payload = backup.toString(2)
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
}
