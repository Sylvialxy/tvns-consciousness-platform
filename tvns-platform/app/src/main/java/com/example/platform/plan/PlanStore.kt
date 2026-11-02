package com.example.platform.plan

import android.content.Context
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class PlanStore(context: Context) {
    private val file = File(context.filesDir, "stimulation/plans.json")
    var loadError: String? = null
        private set
    fun load(): List<StimulationPlan> = try {
        if (!file.exists()) emptyList() else JsonParser().parse(file.readText()).asJsonArray.map { PlanCodec.decode(it.toString()) }
    } catch (error: Exception) { loadError = "方案文件读取失败，请先导出原文件核对：${error.message}"; emptyList() }
    suspend fun saveAll(plans: List<StimulationPlan>) = withContext(Dispatchers.IO) {
        check(loadError == null) { loadError!! }
        val array = JsonArray()
        plans.forEach { array.add(JsonParser().parse(PlanCodec.encode(it))) }
        file.parentFile!!.mkdirs()
        val temporary = File(file.parentFile, "plans.pending")
        FileOutputStream(temporary).use { it.write(array.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
        try { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE) }
        catch (_: java.nio.file.AtomicMoveNotSupportedException) { Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING) }
    }
}
