package io.nekohasekai.sagernet.ui

import android.os.Bundle
import android.view.View
import androidx.annotation.StringRes
import androidx.annotation.XmlRes
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.fragment.app.FragmentManager
import io.nekohasekai.sagernet.R
import io.nekohasekai.sagernet.widget.ListListener

class SettingsFragment : ToolbarFragment(R.layout.layout_config_settings) {

    private val backStackListener = FragmentManager.OnBackStackChangedListener {
        if (isToolbarReady() && view != null) {
            syncToolbar()
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        ViewCompat.setOnApplyWindowInsetsListener(view, ListListener)

        if (childFragmentManager.findFragmentById(R.id.settings) == null) {
            childFragmentManager.beginTransaction()
                .replace(R.id.settings, SettingsPreferenceFragment.newInstance())
                .commitAllowingStateLoss()
        }

        childFragmentManager.addOnBackStackChangedListener(backStackListener)
        syncToolbar()
    }

    override fun onDestroyView() {
        childFragmentManager.removeOnBackStackChangedListener(backStackListener)
        super.onDestroyView()
    }

    fun openSubPage(@XmlRes xmlResId: Int, @StringRes titleResId: Int) {
        if (childFragmentManager.isStateSaved || childFragmentManager.backStackEntryCount > 0) return
        childFragmentManager.beginTransaction()
            .replace(R.id.settings, SettingsPreferenceFragment.newInstance(xmlResId, titleResId))
            .addToBackStack(null)
            .commit()
    }

    override fun onBackPressed(): Boolean {
        if (childFragmentManager.backStackEntryCount > 0) {
            if (!childFragmentManager.isStateSaved) {
                childFragmentManager.popBackStack()
            }
            return true
        }
        return false
    }

    private fun syncToolbar() {
        if (childFragmentManager.backStackEntryCount > 0) {
            val current =
                childFragmentManager.findFragmentById(R.id.settings) as? SettingsPreferenceFragment
            toolbar.setTitle(current?.titleResId ?: R.string.settings)
            toolbar.setNavigationIcon(R.drawable.baseline_arrow_back_24)
            toolbar.setNavigationOnClickListener {
                if (!childFragmentManager.isStateSaved) {
                    childFragmentManager.popBackStack()
                }
            }
        } else {
            toolbar.setTitle(R.string.settings)
            toolbar.setNavigationIcon(R.drawable.ic_navigation_menu)
            toolbar.setNavigationOnClickListener {
                (activity as? MainActivity)?.binding?.drawerLayout?.openDrawer(GravityCompat.START)
            }
        }
    }

}
