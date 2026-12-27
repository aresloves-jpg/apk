package com.foldersorter.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.foldersorter.app.core.Formatting
import com.foldersorter.app.core.JobCenter
import com.foldersorter.app.core.StorageMath
import com.foldersorter.app.core.StorageUtil
import com.foldersorter.app.databinding.ActivityMainBinding
import com.foldersorter.app.ui.HistoryFragment
import com.foldersorter.app.ui.MediaFragment
import com.foldersorter.app.ui.SelectiveFragment
import com.foldersorter.app.ui.SortFragment
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding

    private val legacyPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            updatePermissionUi()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnPermission.setOnClickListener {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                StorageUtil.openAllFilesSettings(this)
            } else {
                if (ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    legacyPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.READ_EXTERNAL_STORAGE,
                            Manifest.permission.WRITE_EXTERNAL_STORAGE
                        )
                    )
                } else {
                    StorageUtil.openAllFilesSettings(this)
                }
            }
        }

        var initializing = true
        binding.bottomNav.setOnItemSelectedListener { item ->
            if (!initializing) showFragment(item.itemId)
            true
        }
        val initial = savedInstanceState?.getInt(KEY_NAV, R.id.navSort) ?: R.id.navSort
        binding.bottomNav.selectedItemId = initial
        initializing = false
        if (savedInstanceState == null) {
            showFragment(initial)
        }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                JobCenter.state.collect { st ->
                    if (st?.isRunning == true) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePermissionUi()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_NAV, binding.bottomNav.selectedItemId)
    }

    private fun updatePermissionUi() {
        val ok = StorageUtil.hasAllFilesAccess(this)
        binding.permissionCard.visibility = if (ok) View.GONE else View.VISIBLE
        val free = StorageMath.freeBytes(StorageUtil.primaryRoot())
        binding.storagePill.text = buildString {
            append(if (ok) "🔓 모든 파일 접근 가능" else "🔒 모든 파일 접근 권한 필요")
            append(" · 남은 공간 ")
            append(free?.let { Formatting.formatSize(it) } ?: "?")
        }
    }

    private fun showFragment(id: Int) {
        val tag = TAG_PREFIX + id
        val fm = supportFragmentManager
        val target = fm.findFragmentByTag(tag)
        val tx = fm.beginTransaction()
        for (f in fm.fragments) {
            if (f is Fragment && f.tag != null && f.tag!!.startsWith(TAG_PREFIX) && f.tag != tag && !f.isHidden) {
                tx.hide(f)
            }
        }
        if (target != null) {
            if (target.isHidden) tx.show(target)
        } else {
            tx.add(R.id.fragmentContainer, createFragment(id), tag)
        }
        tx.commitAllowingStateLoss()
    }

    private fun createFragment(id: Int): Fragment = when (id) {
        R.id.navMedia -> MediaFragment()
        R.id.navSelective -> SelectiveFragment()
        R.id.navHistory -> HistoryFragment()
        else -> SortFragment()
    }

    companion object {
        private const val KEY_NAV = "nav_id"
        private const val TAG_PREFIX = "frag_"
    }
}
