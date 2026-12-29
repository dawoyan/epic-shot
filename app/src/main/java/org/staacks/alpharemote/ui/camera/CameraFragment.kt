package org.staacks.alpharemote.ui.camera

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.databinding.DataBindingUtil
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import org.staacks.alpharemote.MainActivity
import org.staacks.alpharemote.R
import org.staacks.alpharemote.camera.CameraAction
import org.staacks.alpharemote.camera.CameraActionPreset
import org.staacks.alpharemote.databinding.FragmentCameraBinding
import org.staacks.alpharemote.service.AlphaRemoteService
import org.staacks.alpharemote.service.ServiceRunning
import org.staacks.alpharemote.ui.help.HelpDialogFragment


class CameraFragment : Fragment() {

    private var _binding: FragmentCameraBinding? = null
    private var cameraViewModel: CameraViewModel? = null

    override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
    ): View {
        cameraViewModel = ViewModelProvider(this)[CameraViewModel::class.java]

        viewLifecycleOwner.lifecycleScope.launch {
            cameraViewModel?.uiAction?.collect{ action ->
                when (action) {
                    is CameraViewModel.GenericCameraUIAction -> {
                        when (action.action) {
                            CameraViewModel.GenericCameraUIActionType.GOTO_DEVICE_SETTINGS -> gotoDeviceSettings()
                            CameraViewModel.GenericCameraUIActionType.HELP_REMOTE ->
                                HelpDialogFragment().setContent(
                                    R.string.help_camera_remote_title,
                                    R.string.help_camera_remote_text
                                ).show(childFragmentManager, null)
                            CameraViewModel.GenericCameraUIActionType.HELP_FOCUS_BRACKETING ->
                                HelpDialogFragment().setContent(
                                    R.string.help_focus_bracketing_title,
                                    R.string.help_focus_bracketing_text,
                                    R.string.help_focus_bracketing_feedback_label,
                                    R.string.help_focus_bracketing_feedback_url
                                ).show(childFragmentManager, null)
                            CameraViewModel.GenericCameraUIActionType.START_ADVANCED_SEQUENCE -> startAdvancedSequence()
                        }
                    }
                    is CameraViewModel.DefaultRemoteButtonCameraUIAction -> {
                        when (action.button) {
                            DefaultRemoteButton.Button.SHUTTER ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.SHUTTER), action.event)
                            DefaultRemoteButton.Button.SHUTTER_HALF ->
                                sendCameraActionToService(CameraAction(true, null, null, null, CameraActionPreset.SHUTTER_HALF), action.event)
                            DefaultRemoteButton.Button.SELFTIMER_3S -> {
                                if (action.event == MotionEvent.ACTION_UP) {
                                    sendCameraActionToService(CameraAction(false,3.0f,null,null,CameraActionPreset.TRIGGER_ONCE), null)
                                }
                            }
                            DefaultRemoteButton.Button.RECORD ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.RECORD), action.event)
                            DefaultRemoteButton.Button.C1 ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.C1), action.event)
                            DefaultRemoteButton.Button.AF_ON ->
                                sendCameraActionToService(CameraAction(true, null, null, null, CameraActionPreset.AF_ON), action.event)
                            DefaultRemoteButton.Button.ZOOM_IN ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.ZOOM_IN), action.event)
                            DefaultRemoteButton.Button.ZOOM_OUT ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.ZOOM_OUT), action.event)
                            DefaultRemoteButton.Button.FOCUS_FAR ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.FOCUS_FAR), action.event)
                            DefaultRemoteButton.Button.FOCUS_NEAR ->
                                sendCameraActionToService(CameraAction(false, null, null, null, CameraActionPreset.FOCUS_NEAR), action.event)
                        }
                    }
                }
            }
        }

        _binding = DataBindingUtil.inflate(inflater, R.layout.fragment_camera, container, false)
        val binding = _binding!!
        binding.lifecycleOwner = viewLifecycleOwner
        binding.viewModel = cameraViewModel
        binding.defaultRemote.lifecycleOwner = viewLifecycleOwner
        binding.defaultRemote.viewModel = cameraViewModel
        binding.advancedControls.lifecycleOwner = viewLifecycleOwner
        binding.advancedControls.viewModel = cameraViewModel

        viewLifecycleOwner.lifecycleScope.launch {
            cameraViewModel?.uiState?.collect{ state ->
                state.serviceState?.countdown?.let {
                    binding.statusCountdown.base = it
                    binding.statusCountdown.start()
                }
                state.cameraState?.recording?.let {
                    if (it.state) {
                        it.lastChange?.let { time ->
                            binding.statusRecordingTime.base = time
                            binding.statusRecordingTime.start()
                        }
                    } else {
                        binding.statusRecordingTime.stop()
                    }
                }
                state.cameraState?.let {
                    binding.defaultRemote.buttonAfOn.updateCameraState(it)
                    binding.defaultRemote.buttonC1.updateCameraState(it)
                    binding.defaultRemote.buttonFocusFar.updateCameraState(it)
                    binding.defaultRemote.buttonFocusNear.updateCameraState(it)
                    binding.defaultRemote.buttonRecord.updateCameraState(it)
                    binding.defaultRemote.buttonSelftimer3s.updateCameraState(it)
                    binding.defaultRemote.buttonShutter.updateCameraState(it)
                    binding.defaultRemote.buttonShutterHalf.updateCameraState(it)
                    binding.defaultRemote.buttonZoomIn.updateCameraState(it)
                    binding.defaultRemote.buttonZoomOut.updateCameraState(it)
                }
            }
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.constraintLayoutInset) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.updatePadding(
                left = bars.left,
                top = bars.top,
                right = bars.right,
                bottom = 0,
            )
            WindowInsetsCompat.CONSUMED
        }

        return binding.root
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private fun sendCameraActionToService(cameraAction: CameraAction, event: Int?) {
        context?.let {
            AlphaRemoteService.sendCameraAction(it, cameraAction,
                down = event == null || event == MotionEvent.ACTION_DOWN,
                up = event != MotionEvent.ACTION_DOWN)
        }
    }

    private fun gotoDeviceSettings() {
        (activity as MainActivity).navigateTo(R.id.navigation_settings)
    }

    private fun startAdvancedSequence() {
        if (AlphaRemoteService.serviceState.value !is ServiceRunning)
            return

        cameraViewModel?.let { vm ->
            val bulbDuration = if (vm.bulbToggle.get() == true) {vm.bulbDuration.get() ?: 0.0} else {0.0}
            val intervalCount = if (vm.intervalToggle.get() == true) {vm.intervalCount.get() ?: 1} else {1}
            val intervalDuration = if (vm.intervalToggle.get() == true) {vm.intervalDuration.get() ?: 0.0} else {0.0}
            val focusBracketingEnabled = vm.focusBracketingToggle.get() == true
            val focusBracketingPulseMode = vm.focusBracketingPulseMode.get() == true
            val focusBracketingAmount = if (focusBracketingEnabled && !focusBracketingPulseMode) {vm.focusBracketingAmount.get() ?: 0.0} else {0.0}
            val focusBracketingPulses = if (focusBracketingEnabled && focusBracketingPulseMode) {vm.focusBracketingPulses.get() ?: 0} else {0}

            val intent = Intent(context, AlphaRemoteService::class.java).apply {
                action = AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_ACTION
                putExtra(AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_BULB_DURATION_EXTRA, bulbDuration.toFloat())
                putExtra(AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_INTERVAL_COUNT_EXTRA, intervalCount)
                putExtra(AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_INTERVAL_DURATION_EXTRA, intervalDuration.toFloat())
                putExtra(AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_FOCUS_BRACKETING_AMOUNT_EXTRA, focusBracketingAmount.toFloat())
                putExtra(AlphaRemoteService.ADVANCED_SEQUENCE_INTENT_FOCUS_BRACKETING_PULSES_EXTRA, focusBracketingPulses)
            }

            context?.startService(intent)
        }
    }


}