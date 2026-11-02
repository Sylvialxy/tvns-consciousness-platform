package com.example.platform

import android.app.Activity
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
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Layout checks run only in the isolated preview package, which has no device bindings. */
@RunWith(AndroidJUnit4::class)
class WorkspaceLayoutTest {
    @Test fun mainWorkspacesFitTablet() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        assumeTrue(context.packageName.endsWith(".preview"))
        var activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun idle() { instrumentation.waitForIdleSync(); Thread.sleep(400); instrumentation.waitForIdleSync() }
        val allFailures = mutableListOf<String>()
        fun capture(name: String) {
            idle()
            instrumentation.runOnMainSync {
                val root = activity.findViewById<View>(android.R.id.content)
                val origin = IntArray(2); root.getLocationOnScreen(origin)
                val failures = mutableListOf<String>()
                fun inspect(view: View) {
                    if (view.visibility != View.VISIBLE || !view.isShown) return
                    if (view is TextView && view.text.isNotEmpty()) {
                        if (view is com.google.android.material.button.MaterialButton && view.height < 44 * context.resources.displayMetrics.density)
                            failures.add("Button compressed: " + view.text + " height=" + view.height)
                        val point = IntArray(2); view.getLocationOnScreen(point)
                        if (point[1] + view.height > origin[1] + root.height + 2 || point[0] + view.width > origin[0] + root.width + 2)
                            failures.add(view.text.toString().take(45) + " @ " + point.joinToString() + " size=" + view.width + "x" + view.height)
                    }
                    if (view is ViewGroup) for (i in 0 until view.childCount) inspect(view.getChildAt(i))
                }
                inspect(root)
                val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
                root.draw(android.graphics.Canvas(bitmap))
                File(context.getExternalFilesDir(null), name + ".png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                if (failures.isNotEmpty()) allFailures.add(name + ": " + failures.joinToString("; "))
            }
        }
        fun clickLabel(label: String) {
            instrumentation.runOnMainSync {
                fun find(view: View): TextView? {
                    if (view is TextView && view.text.toString() == label && view.isShown) return view
                    if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                    return null
                }
                checkNotNull(find(activity.findViewById(android.R.id.content))).performClick()
            }
        }
        kotlinx.coroutines.runBlocking {
            com.example.platform.plan.PlanExecutionManager.get(context).save(
                com.example.platform.plan.PlanRules.template(com.example.platform.plan.StudyGroup.MEDIAN_TRIGEMINAL)).await()
        }
        for ((label, orientation) in listOf("landscape" to ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            "portrait" to ActivityInfo.SCREEN_ORIENTATION_PORTRAIT)) {
            instrumentation.runOnMainSync { activity.requestedOrientation = orientation }
            idle(); Thread.sleep(800)
            instrumentation.runOnMainSync {
                activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().first()
                activity.supportFragmentManager.popBackStackImmediate(null, androidx.fragment.app.FragmentManager.POP_BACK_STACK_INCLUSIVE)
            }
            capture(label + "-home")
            instrumentation.runOnMainSync { activity.showDeviceFragment() }; capture(label + "-devices")
            clickLabel("信号采集（可选）"); capture(label + "-acquisition")
            instrumentation.runOnMainSync { activity.showPresetFragment() }; capture(label + "-plan")
            instrumentation.runOnMainSync { activity.showExecutionFragment() }; capture(label + "-execution")
            clickLabel("生理信号"); capture(label + "-signals")
            clickLabel("手动调试"); capture(label + "-manual")
            instrumentation.runOnMainSync { activity.showPlanRecordsFragment() }; capture(label + "-records")
        }
        instrumentation.runOnMainSync { activity.finish() }
        assertTrue(allFailures.joinToString("\n"), allFailures.isEmpty())
    }
}
