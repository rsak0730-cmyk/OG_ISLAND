package com.ogisland.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.text.InputType
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.Toast
import com.ogisland.app.service.IslandNotificationListenerService

/** Small first-party reply surface for RemoteInput actions exposed by notification publishers. */
class NotificationReplyActivity : Activity() {
    companion object {
        const val EXTRA_NOTIFICATION_KEY = "notification_key"
        const val EXTRA_ACTION_INDEX = "notification_action_index"
        const val EXTRA_RESULT_KEY = "notification_result_key"
        const val EXTRA_INPUT_LABEL = "notification_input_label"
        const val EXTRA_CHOICES = "notification_input_choices"
        const val EXTRA_ALLOW_FREE_FORM = "notification_allow_free_form"
    }

    private var notificationKey: String = ""
    private var actionIndex: Int = -1
    private var resultKey: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        notificationKey = intent.getStringExtra(EXTRA_NOTIFICATION_KEY).orEmpty()
        actionIndex = intent.getIntExtra(EXTRA_ACTION_INDEX, -1)
        resultKey = intent.getStringExtra(EXTRA_RESULT_KEY).orEmpty()
        val label = intent.getStringExtra(EXTRA_INPUT_LABEL).orEmpty().ifBlank { "Reply" }
        val choices = intent.getStringArrayListExtra(EXTRA_CHOICES).orEmpty()
        val allowFreeForm = intent.getBooleanExtra(EXTRA_ALLOW_FREE_FORM, true)
        if (notificationKey.isBlank() || actionIndex < 0 || resultKey.isBlank() || (!allowFreeForm && choices.isEmpty())) {
            finish()
            return
        }

        if (!allowFreeForm) {
            AlertDialog.Builder(this)
                .setTitle(label)
                .setItems(choices.toTypedArray()) { _, index -> send(choices[index]) }
                .setNegativeButton("Cancel") { _, _ -> finish() }
                .setOnCancelListener { finish() }
                .show()
            return
        }

        val input = AutoCompleteTextView(this).apply {
            hint = label
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
            setSingleLine(true)
            setPadding(24, 18, 24, 18)
            if (choices.isNotEmpty()) {
                threshold = 1
                setAdapter(ArrayAdapter(this@NotificationReplyActivity, android.R.layout.simple_dropdown_item_1line, choices))
            }
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(label)
            .setMessage(if (choices.isNotEmpty()) "Choose a suggestion or type a reply." else null)
            .setView(input)
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setPositiveButton("Send", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val text = input.text?.toString()?.trim().orEmpty()
                if (text.isBlank()) {
                    input.error = "Enter a reply"
                } else if (send(text)) {
                    dialog.dismiss()
                }
            }
            input.requestFocus()
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        }
        dialog.setOnCancelListener { finish() }
        dialog.show()
    }

    private fun send(text: String): Boolean {
        val sent = IslandNotificationListenerService.sendRemoteInput(notificationKey, actionIndex, resultKey, text)
        if (sent) {
            Toast.makeText(this, "Reply sent", Toast.LENGTH_SHORT).show()
            finish()
        } else {
            Toast.makeText(this, "This reply action is no longer available", Toast.LENGTH_LONG).show()
            finish()
        }
        return sent
    }
}
