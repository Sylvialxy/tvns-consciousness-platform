package com.example.platform

import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.platform.controller.MainActivity
import com.example.platform.ui.fragments.HeartRateLoopFragment
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Android view hierarchy regression: unit-test view stubs cannot detect double parenting. */
@RunWith(AndroidJUnit4::class)
class HeartRateLoopEntryTest {
    private fun buttons(root: View): List<Button> = buildList {
        if(root is Button) add(root)
        if(root is ViewGroup) for(i in 0 until root.childCount) addAll(buttons(root.getChildAt(i)))
    }

    @Test fun thresholdPageCanBeOpenedAndReenteredWithoutDoubleParenting() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            repeat(2) {
                scenario.onActivity { activity ->
                    activity.supportFragmentManager.executePendingTransactions()
                    assertTrue(activity.findViewById<View>(R.id.experiment_card).performClick())
                    activity.supportFragmentManager.executePendingTransactions()
                    val fragment=activity.supportFragmentManager.findFragmentById(R.id.fragment_container)
                    assertTrue(fragment is HeartRateLoopFragment)
                    val root=requireNotNull(fragment?.view)
                    val controls=buttons(root)
                    listOf("窗口设置","触发规则","A/B 参数","实验记录 ▴","开始闭环","停止").forEach { label ->
                        assertEquals("Each control must be attached once: $label",1,controls.count { it.text.toString()==label })
                    }
                    assertEquals(2,controls.count { it.text.toString()=="?" })
                    assertTrue(activity.supportFragmentManager.popBackStackImmediate())
                }
            }
        }
    }
}
