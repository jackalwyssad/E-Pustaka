package com.example.perpustakaan2.ui

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.User
import com.example.perpustakaan2.data.model.durationText
import com.example.perpustakaan2.data.repository.EpustakaApi
import com.example.perpustakaan2.databinding.DialogLoanDemoBinding
import com.example.perpustakaan2.util.Constants
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal fun AdminDashboardActivity.showLoanDemoDialog(
    settings: JSONObject, users: List<User>, saved: (JSONObject) -> Unit
) {
    val b = DialogLoanDemoBinding.inflate(layoutInflater)
    val dialog = MaterialAlertDialogBuilder(this).setView(b.root).create()
    val accounts = users.sortedBy { it.nama.lowercase() }
    val labels = listOf("Pilih akun") + accounts.map {
        listOf(it.nama, it.email).filter(String::isNotBlank).joinToString(" · ").ifBlank { it.id }
    }
    b.spinnerAccount.adapter = ArrayAdapter(this, R.layout.item_spinner_selected, labels).apply {
        setDropDownViewResource(R.layout.item_spinner_dropdown)
    }
    b.spinnerAccount.setSelection(accounts.indexOfFirst { it.id == settings.optString("userId") } + 1)
    b.etRegular.setText(settings.getInt("regularSeconds").toString())
    b.etQuick.setText(settings.getInt("quickSeconds").toString())
    b.switchDemo.isChecked = settings.getBoolean("enabled")

    fun render(saving: Boolean = false) {
        val enabled = b.switchDemo.isChecked
        val regular = b.etRegular.text.toString().toIntOrNull() ?: 0
        val quick = b.etQuick.text.toString().toIntOrNull() ?: 0
        b.tvSummary.text = when {
            !enabled -> "Durasi normal berlaku untuk semua akun. Reguler 7 hari dan sesi kilat 2 jam."
            regular !in 10..3600 || quick !in 10..3600 -> "Periksa durasi reguler dan sesi kilat."
            else -> "Reguler ${durationText(regular)} · Kilat ${durationText(quick)}\nPengingat muncul saat separuh waktu tersisa atau lebih dekat ke jatuh tempo."
        }
        b.spinnerAccount.isEnabled = enabled && !saving
        b.tilRegular.isEnabled = enabled && !saving
        b.tilQuick.isEnabled = enabled && !saving
        b.switchDemo.isEnabled = !saving
        b.btnCancel.isEnabled = !saving
        b.btnSave.isEnabled = !saving
        b.btnSave.text = if (saving) "Menyimpan…" else "Simpan"
        dialog.setCancelable(!saving)
    }
    b.switchDemo.setOnCheckedChangeListener { _, _ ->
        b.tvError.visibility = View.GONE
        render()
    }
    b.etRegular.doAfterTextChanged { render() }
    b.etQuick.doAfterTextChanged { render() }
    b.btnCancel.setOnClickListener { dialog.dismiss() }
    fun error(message: String) {
        b.tvError.text = message
        b.tvError.visibility = View.VISIBLE
    }
    b.btnSave.setOnClickListener {
        val enabled = b.switchDemo.isChecked
        val payload = JSONObject().put("enabled", enabled)
        if (enabled) {
            val user = accounts.getOrNull(b.spinnerAccount.selectedItemPosition - 1)
                ?: return@setOnClickListener error("Pilih akun untuk menjalankan demo.")
            val regular = b.etRegular.text.toString().toIntOrNull() ?: 0
            val quick = b.etQuick.text.toString().toIntOrNull() ?: 0
            if (regular !in 10..3600 || quick !in 10..3600) {
                return@setOnClickListener error("Setiap durasi harus antara 10 dan 3.600 detik.")
            }
            payload.put("userId", user.id).put("regularSeconds", regular).put("quickSeconds", quick)
        }
        b.tvError.visibility = View.GONE
        render(saving = true)
        lifecycleScope.launch {
            try {
                val result = EpustakaApi().post("/admin/library/demo", payload)
                saved(result)
                dialog.dismiss()
                Toast.makeText(this@showLoanDemoDialog,
                    if (enabled) "Mode demo aktif untuk akun pilihan." else "Mode demo dinonaktifkan.",
                    Toast.LENGTH_SHORT).show()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                render()
                error(Constants.translateError(failure, "Pengaturan belum tersimpan. Coba lagi."))
            }
        }
    }
    render()
    dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    dialog.show()
}
