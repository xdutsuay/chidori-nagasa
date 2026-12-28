package com.xdutsuay.chidori.coordinator.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.fragment.findNavController
import com.xdutsuay.chidori.R
import com.xdutsuay.chidori.theme.PlaygroundTheme

/**
 * Hub "Needs you" inbox — lists blocked desktop runs grouped by desktop and
 * deep-links into Chidori Desktop monitor for approve/reject.
 */
class NeedsYouInboxFragment : Fragment() {

    private val viewModel: NeedsYouInboxViewModel by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View = ComposeView(inflater.context).apply {
        layoutParams = LayoutParams(MATCH_PARENT, MATCH_PARENT)
        setContent {
            PlaygroundTheme {
                val items by viewModel.items.collectAsStateWithLifecycle()
                val loading by viewModel.loading.collectAsStateWithLifecycle()
                val status by viewModel.statusMessage.collectAsStateWithLifecycle()
                val staleInstanceIds by viewModel.staleInstanceIds.collectAsStateWithLifecycle()
                NeedsYouInboxScreen(
                    items = items,
                    loading = loading,
                    statusMessage = status,
                    staleInstanceIds = staleInstanceIds,
                    onBack = { findNavController().popBackStack() },
                    onItemClick = { item ->
                        // Only navigate when the desktop is still paired; an
                        // unpaired row clears its stale deep link and stays here.
                        if (viewModel.openItem(item) &&
                            findNavController().currentDestination?.id == R.id.nav_needs_you
                        ) {
                            findNavController().navigate(R.id.action_needs_you_to_chidori)
                        }
                    },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Foreground-only polling; returning resets every desktop's backoff.
        viewModel.onForeground()
    }

    override fun onPause() {
        viewModel.onBackground()
        super.onPause()
    }
}
