package com.example.platform.plan

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.example.platform.sj01.StimulationRole

/** Explicit decode rejects incomplete/unknown schemas instead of Gson's unsafe null defaults. */
object PlanCodec {
    private val gson = Gson()
    fun encode(plan: StimulationPlan): String = JsonObject().apply {
        addProperty("schema", 1); add("plan", gson.toJsonTree(plan))
    }.toString()
    fun decode(text: String): StimulationPlan {
        val root = JsonParser().parse(text).asJsonObject
        require(root.get("schema").asInt == 1) { "不支持的方案文件版本" }
        val p = root.getAsJsonObject("plan")
        fun JsonObject.s(key: String) = get(key).asString
        fun JsonObject.i(key: String) = get(key).asInt
        val stages = p.getAsJsonArray("stages").map { element ->
            val s = element.asJsonObject
            val stimulus = s.get("stimulus")?.takeUnless { it.isJsonNull }?.asJsonObject?.let { v ->
                StageStimulus(StimulationRole.valueOf(v.s("role")), v.i("modeId"), v.i("level"), v.i("waveform"),
                    v.get("frequencyHz").asDouble, v.i("pulseWidthUs"), v.i("burstCycles"), v.get("burstFrequencyHz").asDouble,
                    v.get("onSeconds").asDouble, v.get("offSeconds").asDouble)
            }
            PlanStage(s.s("id"), s.s("name"), StageKind.valueOf(s.s("kind")), s.i("durationSeconds"), stimulus)
        }
        return StimulationPlan(p.s("id"), p.i("revision"), p.s("name"), StudyGroup.valueOf(p.s("group")), stages,
            ControlCondition.valueOf(p.s("controlCondition")), p.s("controlDescription"), p.get("requireEcg").asBoolean,
            p.get("requireEeg").asBoolean, p.s("notes"), p.get("updatedAtMs").asLong).also {
            require(it.id.isNotBlank() && it.revision > 0 && stages.size <= 50)
            require(stages.all { s -> s.durationSeconds >= 0 && (s.kind == StageKind.STIMULATION) == (s.stimulus != null) })
        }
    }
}
