package com.example.platform.ui.fragments

import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import com.example.platform.R
import com.example.platform.controller.MainActivity
import com.example.platform.logic.AppMode

class ExperimentSelectionFragment : Fragment(R.layout.fragment_experiment_selection) {
    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val activity = requireActivity() as MainActivity
        view.findViewById<View>(R.id.experiment_heart_rate_entry).setOnClickListener {
            activity.onModeChanged(AppMode.HEART_RATE_TRIGGER)
        }
        view.findViewById<View>(R.id.experiment_rmssd_entry).setOnClickListener {
            activity.onModeChanged(AppMode.EXPERIMENT)
        }
    }
    override fun onResume() {
        super.onResume()
        (requireActivity() as MainActivity).onModeChanged(AppMode.IDLE)
    }
}
