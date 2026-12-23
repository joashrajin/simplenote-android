package com.automattic.simplenote.utils

import android.app.Dialog
import android.os.Bundle
import androidx.fragment.app.DialogFragment
import com.automattic.simplenote.databinding.ProgressbarDialogBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder

class SimplenoteProgressDialogFragment : DialogFragment() {

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        retainInstance = true
        isCancelable = false

        // Retained instances skip onCreate on config changes, so a saved state here means the host
        // was rebuilt after process death: the request that would dismiss this dialog is gone.
        if (savedInstanceState != null) {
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
