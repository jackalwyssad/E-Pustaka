package com.example.perpustakaan2.ui.fragment

import android.content.res.ColorStateList
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.perpustakaan2.R
import com.example.perpustakaan2.data.model.readingStreak
import com.example.perpustakaan2.data.model.untilMidnightWib
import com.example.perpustakaan2.util.Constants
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch

internal fun Fragment.observeStreak(uid: String, icon: ImageView, label: TextView, detailed: Boolean = false) {
    val profile = FirebaseFirestore.getInstance().collection(Constants.COLLECTION_USERS).document(uid)
    viewLifecycleOwner.lifecycleScope.launch {
        viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            profile.snapshots()
                .map { (it.getLong("streakHari") ?: 0).toInt() to (it.getLong("terakhirBaca") ?: 0L) }
                .distinctUntilChanged()
                .retryWhen { _, _ ->
                    label.text = "Streak belum tersedia"
                    delay(10_000)
                    true
                }
                .collectLatest { (days, lastRead) ->
                    while (true) {
                        val now = System.currentTimeMillis()
                        val streak = readingStreak(days, lastRead, now)
                        val color = if (streak.readToday) R.color.streak_fire else R.color.streak_inactive
                        icon.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(icon.context, color))
                        val status = if (streak.readToday) "Sudah baca hari ini" else "Belum baca hari ini"
                        val summary = "Streak ${streak.days} hari · $status"
                        label.text = if (detailed) summary else "${streak.days} Hari"
                        label.contentDescription = summary
                        if (!detailed) {
                            (icon.parent as android.view.View).setOnClickListener {
                                Toast.makeText(it.context, summary, Toast.LENGTH_SHORT).show()
                            }
                        }
                        delay(untilMidnightWib(now))
                    }
                }
        }
    }
}
