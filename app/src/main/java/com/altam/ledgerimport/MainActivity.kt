package com.altam.ledgerimport

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    AppScreen()
                }
            }
        }
    }
}

@Composable
fun AppScreen(vm: ImportViewModel = viewModel()) {
    val ui by vm.ui.collectAsState()
    val ctx = LocalContext.current
    var editSettings by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var urlText by remember { mutableStateOf(ui.url) }
    var keyText by remember { mutableStateOf("") }
    var accessCode by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.load(uri)
    }

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .padding(top = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("استيراد كشف الحسابات", style = MaterialTheme.typography.headlineSmall)

        // ===== الإعدادات =====
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!ui.keySaved || editSettings) {
                    OutlinedTextField(
                        value = urlText, onValueChange = { urlText = it },
                        label = { Text("رابط Supabase") }, modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = keyText, onValueChange = { keyText = it },
                        label = { Text("مفتاح Supabase (يُحفظ مشفّراً على الجهاز)") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    OutlinedTextField(
                        value = accessCode, onValueChange = { accessCode = it },
                        label = { Text("رمز الوصول لهذا الجهاز") },
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(), singleLine = true
                    )
                    Button(onClick = {
                        vm.saveSettings(urlText, keyText, accessCode); keyText = ""; accessCode = ""; editSettings = false
                    }) { Text("حفظ وتفعيل الجهاز") }
                } else {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text("المفتاح محفوظ ✓", Modifier.weight(1f))
                        TextButton(onClick = { editSettings = true }) { Text("تغيير") }
                    }
                }
            }
        }

        Button(
            onClick = { picker.launch(arrayOf("application/pdf")) },
            enabled = ui.keySaved && ui.busy == null,
            modifier = Modifier.fillMaxWidth()
        ) { Text("اختيار ملف الكشف (PDF)") }

        if (ui.busy != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.padding(4.dp))
                Text(ui.busy ?: "")
            }
        }

        ui.error?.let {
            Card(Modifier.fillMaxWidth()) {
                Text(it, Modifier.padding(12.dp), color = Color(0xFFB00020))
            }
        }

        // ===== ملخص الملف =====
        val p = ui.parse
        if (p != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("الملف: ${ui.fileName}", style = MaterialTheme.typography.titleSmall)
                    Text("الصفحات: ${p.pages} | السجلات: ${p.records.size}")
                    Text("أرقام الحسابات الفريدة: ${p.records.map { it.number }.toSet().size}")
                    Text(
                        "مدين: ${p.records.count { (it.signed?.signum() ?: 0) < 0 }} | " +
                            "دائن: ${p.records.count { (it.signed?.signum() ?: 0) > 0 }} | " +
                            "صفر: ${p.records.count { it.signed?.signum() == 0 }} | " +
                            "غير محدد: ${p.records.count { it.signed == null }}"
                    )
                    Text("العملات: " + p.records.groupingBy { it.currency }.eachCount().entries.joinToString("، ") { "${it.key} ${it.value}" })
                    if (p.errors.isNotEmpty()) {
                        Text("أخطاء (يجب إصلاحها قبل الاستيراد):", color = Color(0xFFB00020))
                        p.errors.take(15).forEach { Text("• $it", color = Color(0xFFB00020)) }
                    }
                }
            }

            ui.compare?.let { c ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("المقارنة مع القاعدة (الحالية: ${c.existing})", style = MaterialTheme.typography.titleSmall)
                        Text("تغيّرت: ${c.changed} | جديدة: ${c.newRows.size} | بلا تغيير: ${c.unchanged}")
                        if (c.changedRows.isNotEmpty()) {
                            Text("⬆ الحسابات المتغيرة — تظهر أولاً", color = Color(0xFFB26A00), style = MaterialTheme.typography.titleSmall)
                            c.changedRows.forEach { r ->
                                Text("↕ ${r.key} ${r.name} | الرصيد الجديد: ${r.signed?.toPlainString() ?: "غير محدد"}", color = Color(0xFFB26A00))
                            }
                        }
                        if (c.newRows.isNotEmpty()) {
                            Text("الحسابات الجديدة")
                            c.newRows.forEach { Text("＋ ${it.key} ${it.name}") }
                        }
                        if (c.signFlips.isNotEmpty()) {
                            Text("⚠️ تغيّرت الإشارة (مدين/دائن) في:", color = Color(0xFFB26A00))
                            c.signFlips.forEach { Text("• $it", color = Color(0xFFB26A00)) }
                        }
                        if (c.absent.isNotEmpty()) {
                            Text("حسابات في القاعدة وغائبة عن الكشف (${c.absent.size}):")
                            c.absent.forEach { Text("− ${it.key} ${it.name}") }
                            Text("سيتم حذف هذه الحسابات نهائياً عند اعتماد الاستيراد.", color = Color(0xFFB00020))
                        }
                    }
                }
            }

            OutlinedTextField(
                value = ui.date, onValueChange = { vm.setDate(it) },
                label = { Text("تاريخ الكشف (yyyy-MM-dd)") },
                isError = ui.date.isNotEmpty() && !vm.dateValid(),
                modifier = Modifier.fillMaxWidth(), singleLine = true
            )

            Button(
                onClick = { confirm = true },
                enabled = ui.busy == null && p.errors.isEmpty() && vm.dateValid() && ui.compare != null,
                modifier = Modifier.fillMaxWidth()
            ) { Text("اعتماد الاستيراد") }
        }

        // ===== التقرير =====
        ui.report?.let { rep ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SelectionContainer { Text(rep) }
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("report", rep))
                    }) { Text("نسخ التقرير") }
                }
            }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("تأكيد الاستيراد") },
            text = {
                Text(
                    "سيتم تحديث الأرصدة بتاريخ ${ui.date}.\nوسيتم حذف جميع الحسابات الغائبة عن الكشف نهائياً من قاعدة البيانات. لا يمكن التراجع عن هذا الحذف."
                )
            },
            confirmButton = { TextButton(onClick = { confirm = false; vm.runImport() }) { Text("اعتماد") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("إلغاء") } }
        )
    }
}
