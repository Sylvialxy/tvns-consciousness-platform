package com.example.platform.plan

import com.google.gson.Gson
import java.io.File
import java.io.FileOutputStream

object ControlAudit {
    @Synchronized fun append(root: File, event: Map<String, Any?>) {
        root.mkdirs()
        FileOutputStream(File(root, "manual_events.jsonl"), true).use {
            it.write((Gson().toJson(event) + "\n").toByteArray(Charsets.UTF_8)); it.fd.sync()
        }
    }
}
