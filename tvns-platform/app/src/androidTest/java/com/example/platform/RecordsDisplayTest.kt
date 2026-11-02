package com.example.platform

import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.example.platform.controller.MainActivity
import com.example.platform.plan.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class RecordsDisplayTest {
    @Test fun cardTableAndPaginationShareRecords() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".preview"))
        val manager = PlanExecutionManager.get(context)
        val created = (0 until 12).map { i -> File(manager.runsRoot, "ui_records_test_$i").apply {
            mkdirs()
            val plan = PlanRules.template(StudyGroup.MEDIAN_TRIGEMINAL).copy(name = "测试方案 %02d".format(i))
            File(this, "plan.json").writeText(PlanCodec.encode(plan))
            val result = listOf("COMPLETED", "FAULTED", "ABORTED")[i % 3]
            File(this, "summary.json").writeText("""{"result":"$result","stopConfirmed":${i % 3 != 1},"subjectCode":"P%02d","startedAt":"2026-10-29T%02d:00:00Z"}""".format(i, i))
        } }
        var activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun idle() { instrumentation.waitForIdleSync(); Thread.sleep(450); instrumentation.waitForIdleSync() }
        fun texts(): List<TextView> {
            val found = mutableListOf<TextView>()
            fun walk(view: View) {
                if (!view.isShown) return
                if (view is TextView) found.add(view)
                if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
            walk(activity.findViewById(android.R.id.content)); return found
        }
        fun click(label: String) { instrumentation.runOnMainSync { texts().first { it.text.toString() == label }.performClick() }; idle() }
        fun capture(name: String) {
            instrumentation.runOnMainSync {
                val root = activity.findViewById<View>(android.R.id.content)
                val position = IntArray(2); root.getLocationOnScreen(position)
                texts().forEach {
                    if (it is com.google.android.material.button.MaterialButton)
                        assertTrue("Compressed " + it.text + " height=" + it.height, it.height >= 44 * context.resources.displayMetrics.density)
                    val point = IntArray(2); it.getLocationOnScreen(point)
                    assertTrue("Bottom overflow: " + it.text, point[1] + it.height <= position[1] + root.height + 2)
                }
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(android.graphics.Canvas(bitmap))
                File(context.getExternalFilesDir(null), name + ".png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        try {
            for ((name, orientation) in listOf("portrait" to ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
                "landscape" to ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
                instrumentation.runOnMainSync { activity.requestedOrientation = orientation }; idle(); Thread.sleep(600)
                instrumentation.runOnMainSync {
                    activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).filterIsInstance<MainActivity>().first()
                    activity.showPlanRecordsFragment()
                }; idle()
                click("卡片视图"); capture("records-$name-cards")
                click("下一页")
                var anchor = ""
                instrumentation.runOnMainSync { anchor = texts().first { it.text.startsWith("测试方案") }.text.toString() }
                click("表格视图"); capture("records-$name-table")
                instrumentation.runOnMainSync { assertTrue(texts().any { it.text.toString() == anchor }) }
                click("卡片视图")
                instrumentation.runOnMainSync { assertTrue(texts().any { it.text.toString() == anchor }) }
            }
            // A phone-width content pane without changing global device size or density.
            instrumentation.runOnMainSync {
                val pane = activity.findViewById<View>(R.id.fragment_container)
                pane.layoutParams = pane.layoutParams.apply { width = PlanUi.dp(context, 411); height = PlanUi.dp(context, 560) }
            }; idle()
            click("卡片视图"); capture("records-narrow-cards")
            click("表格视图"); capture("records-narrow-table")
            click("筛选 / 刷新")
            androidx.test.espresso.Espresso.onView(androidx.test.espresso.matcher.ViewMatchers.withText("已完成"))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isDialog())
                .perform(androidx.test.espresso.action.ViewActions.click())
            idle()
            instrumentation.runOnMainSync { assertFalse(texts().any { it.text.toString() == "异常中止" }) }
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
            created.forEach { directory -> check(directory.parentFile == manager.runsRoot); directory.deleteRecursively() }
        }
    }
}
