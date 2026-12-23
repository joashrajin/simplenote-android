package com.automattic.simplenote.utils

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.automattic.simplenote.databinding.ProgressbarDialogBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SimplenoteProgressDialogFragment : DialogFragment() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        isCancelable = false

        val sessionViewModel = ViewModelProvider(this)[SessionViewModel::class.java]
        if (savedInstanceState == null) {
            sessionViewModel.isActiveSession = true
        } else if (!sessionViewModel.isActiveSession) {
            // The ViewModel survives configuration changes but not process death, so an inactive
            // session with saved state means the request that would dismiss this dialog is gone.
            showsDialog = false
            dismissAllowingStateLoss()
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val binding = ProgressbarDialogBinding.inflate(requireActivity().layoutInflater)
        binding.message.text = arguments?.getString(KEY_MESSAGE) ?: ""

        return MaterialAlertDialogBuilder(requireContext())
            .setView(binding.root)
            .create()
    }

    override fun dismiss() {
        val fm = try {
            parentFragmentManager
        } catch (_: IllegalStateException) {
            return
        }
        if (fm.isStateSaved) {
            dismissAllowingStateLoss()
        } else {
            super.dismiss()
        }
    }

    class SessionViewModel : ViewModel() {
        var isActiveSession: Boolean = false
    }

    companion object {
        @JvmField
        val TAG: String = com.simperium.android.ProgressDialogFragment::class.java.simpleName

        private const val KEY_MESSAGE = "KEY_MESSAGE"

        @JvmStatic
        fun newInstance(message: String): SimplenoteProgressDialogFragment {
            val fragment = SimplenoteProgressDialogFragment()
            val bundle = Bundle()
            bundle.putString(KEY_MESSAGE, message)
            fragment.arguments = bundle
            return fragment
        }
    }
}
