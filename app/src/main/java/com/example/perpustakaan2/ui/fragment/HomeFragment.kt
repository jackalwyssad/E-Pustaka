package com.example.perpustakaan2.ui.fragment

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.perpustakaan2.R
import com.example.perpustakaan2.adapter.BookAdapter
import com.example.perpustakaan2.adapter.CategoryChipAdapter
import com.example.perpustakaan2.adapter.PopularBookAdapter
import com.example.perpustakaan2.data.model.Book
import com.example.perpustakaan2.data.model.Category
import com.example.perpustakaan2.data.repository.AuthRepository
import com.example.perpustakaan2.data.repository.BookRepository
import com.example.perpustakaan2.data.repository.CategoryRepository
import com.example.perpustakaan2.databinding.DialogAllCategoriesBinding
import com.example.perpustakaan2.databinding.FragmentHomeBinding
import com.example.perpustakaan2.ui.BookDetailActivity
import com.example.perpustakaan2.ui.MainActivity
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.card.MaterialCardView
import com.example.perpustakaan2.util.Constants
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Tab Beranda di MainActivity: tampilkan sapaan & streak baca, chip kategori, buku populer, dan katalog buku.
// Memakai layout fragment_home.xml dan dialog_all_categories.xml dengan CategoryChipAdapter, PopularBookAdapter, dan BookAdapter.
// Terhubung ke AuthRepository, BookRepository, dan CategoryRepository; mengarah ke BookDetailActivity serta SearchFragment (via MainActivity).
class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val binding get() = _binding!!

    private val authRepository = AuthRepository()
    private val bookRepository = BookRepository()
    private val categoryRepository = CategoryRepository()

    private lateinit var categoryAdapter: CategoryChipAdapter
    private lateinit var popularBookAdapter: PopularBookAdapter
    private lateinit var bookAdapter: BookAdapter

    private var allBooks: List<Book> = emptyList()
    private var allCategories: List<Category> = emptyList()
    private var selectedCategoryId: String? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupRecyclerViews()
        setupListeners()
        observeData()
    }

    // Pasang list horizontal kategori, buku populer, dan list vertikal koleksi buku.
    private fun setupRecyclerViews() {
        categoryAdapter = CategoryChipAdapter { category ->
            selectedCategoryId = category?.id
            updateCollectionHeading()
            filterBooks()
        }
        binding.rvCategories.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = categoryAdapter
        }

        popularBookAdapter = PopularBookAdapter { book ->
            openBookDetail(book.id)
        }
        binding.rvPopularBooks.apply {
            layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            adapter = popularBookAdapter
        }

        bookAdapter = BookAdapter { book ->
            openBookDetail(book.id)
        }
        binding.rvBooks.apply {
            layoutManager = LinearLayoutManager(context)
            adapter = bookAdapter
        }
    }

    // Tangani pull-to-refresh, pintasan pencarian, lihat semua kategori, dan lihat semua buku populer.
    private fun setupListeners() {
        binding.swipeRefresh.setOnRefreshListener {
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    // Hasil dari server memperbarui daftar melalui listener yang sudah terpasang.
                    val db = FirebaseFirestore.getInstance()
                    refreshGreeting()
                    db.collection(Constants.COLLECTION_CATEGORIES).get(Source.SERVER).await()
                    db.collection(Constants.COLLECTION_BOOKS).get(Source.SERVER).await()
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    android.widget.Toast.makeText(requireContext(), "Belum bisa menyegarkan katalog.", android.widget.Toast.LENGTH_SHORT).show()
                } finally {
                    _binding?.swipeRefresh?.isRefreshing = false
                }
            }
        }

        binding.cardSearchShortcut.setOnClickListener {
            (activity as? MainActivity)?.navigateToSearch()
        }

        binding.tvSeeAllCategories.setOnClickListener {
            showAllCategoriesSheet()
        }

        binding.tvSeeAllPopular.setOnClickListener {
            (activity as? MainActivity)?.navigateToSearch(sortByPopular = true)
        }
    }

    private suspend fun refreshGreeting() {
        val current = authRepository.currentUser ?: return
        val name = authRepository.getUserProfile(current.uid).getOrNull()?.nama
        _binding?.tvGreeting?.text = "Halo, ${name?.takeIf { it.isNotBlank() } ?: current.displayName ?: "Pembaca"}"
    }

    private fun observeData() {
        val currentUser = authRepository.currentUser
        if (currentUser != null) {
            observeStreak(currentUser.uid, binding.ivStreak, binding.tvStreakDays)
            viewLifecycleOwner.lifecycleScope.launch { refreshGreeting() }
        } else {
            binding.tvGreeting.text = "Halo, Tamu"
            binding.tvStreakDays.text = "0 Hari"
        }

        viewLifecycleOwner.lifecycleScope.launch {
            categoryRepository.getCategoriesFlow().collectLatest { categories ->
                allCategories = categories
                if (categories.none { it.id == selectedCategoryId }) {
                    selectedCategoryId = null
                    filterBooks()
                }
                categoryAdapter.submitList(categories, selectedCategoryId)
                updateCollectionHeading()
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            bookRepository.getBooksFlow().collectLatest { books ->
                allBooks = books
                val popular = books.sortedByDescending { it.jumlahPeminjam }.take(5)
                popularBookAdapter.submitList(popular)
                binding.layoutPopularSection.visibility = if (popular.isNotEmpty()) View.VISIBLE else View.GONE
                filterBooks()
            }
        }
    }

    // Perbarui judul bagian koleksi sesuai nama kategori yang sedang dipilih.
    private fun updateCollectionHeading() {
        val selectedName = allCategories.firstOrNull { it.id == selectedCategoryId }?.namaKategori
        binding.tvCollectionTitle.text = if (selectedName.isNullOrBlank()) {
            "Koleksi Buku"
        } else {
            "Koleksi · $selectedName"
        }
    }

    // Tampilkan bottom sheet seluruh kategori lengkap dengan jumlah buku tiap kategori untuk filter cepat.
    private fun showAllCategoriesSheet() {
        val ctx = context ?: return
        val sheet = BottomSheetDialog(ctx)
        val sheetBinding = DialogAllCategoriesBinding.inflate(layoutInflater)
        sheet.setContentView(sheetBinding.root)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        sheetBinding.btnCloseAllCategories.setOnClickListener { sheet.dismiss() }
        sheetBinding.tvAllCategoriesSubtitle.text =
            "${allCategories.size} kategori tersedia • pilih untuk menyaring buku"

        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        val countsByCategoryId = allBooks.groupingBy { it.kategoriId }.eachCount()
        val entries: List<Pair<Category?, Int>> =
            listOf(null to allBooks.size) + allCategories.map { cat ->
                cat to (countsByCategoryId[cat.id] ?: 0)
            }

        entries.forEachIndexed { idx, (category, bookCount) ->
            val isSelected = category?.id == selectedCategoryId
            val label = category?.namaKategori ?: "Semua Buku"

            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(14), dp(16), dp(14))
            }

            val titleView = TextView(ctx).apply {
                text = label
                textSize = 14.5f
                setTypeface(typeface, if (isSelected) Typeface.BOLD else Typeface.NORMAL)
                setTextColor(ContextCompat.getColor(ctx, if (isSelected) R.color.primary else R.color.text_primary))
            }
            row.addView(titleView, LinearLayout.LayoutParams(0, -2, 1f).apply { marginEnd = dp(10) })

            val countPill = TextView(ctx).apply {
                text = "$bookCount buku"
                textSize = 11.5f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, if (isSelected) R.color.primary else R.color.text_secondary))
                setBackgroundResource(if (isSelected) R.drawable.bg_badge_primary else R.drawable.bg_badge_neutral)
                setPadding(dp(10), dp(4), dp(10), dp(4))
            }
            row.addView(countPill, LinearLayout.LayoutParams(-2, -2))

            if (isSelected) {
                val checkIcon = ImageView(ctx).apply {
                    setImageResource(R.drawable.ic_check_circle)
                    imageTintList = ContextCompat.getColorStateList(ctx, R.color.primary)
                    contentDescription = "Dipilih"
                }
                row.addView(checkIcon, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(10) })
            }

            val card = MaterialCardView(ctx).apply {
                radius = dp(14).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                strokeColor = ContextCompat.getColor(ctx, if (isSelected) R.color.primary else R.color.outline)
                setCardBackgroundColor(ContextCompat.getColor(ctx, if (isSelected) R.color.primary_light else R.color.surface))
                isClickable = true
                isFocusable = true
                addView(row, LinearLayout.LayoutParams(-1, -2))
                setOnClickListener {
                    selectedCategoryId = category?.id
                    categoryAdapter.submitList(allCategories, selectedCategoryId)
                    val chipPos = if (category == null) 0 else (allCategories.indexOfFirst { it.id == category.id } + 1).coerceAtLeast(0)
                    binding.rvCategories.smoothScrollToPosition(chipPos)
                    updateCollectionHeading()
                    filterBooks()
                    sheet.dismiss()
                    binding.scrollHome.post {
                        binding.scrollHome.smoothScrollTo(0, binding.tvCollectionTitle.top)
                    }
                }
            }

            val lp = LinearLayout.LayoutParams(-1, -2).apply {
                if (idx > 0) topMargin = dp(8)
            }
            sheetBinding.layoutAllCategoriesList.addView(card, lp)
        }

        sheet.show()
    }

    // Saring daftar buku sesuai kategori aktif lalu tampilkan teks kosong jika tidak ada hasil.
    private fun filterBooks() {
        val filtered = if (selectedCategoryId == null) {
            allBooks
        } else {
            allBooks.filter { it.kategoriId == selectedCategoryId }
        }
        bookAdapter.submitList(filtered)
        binding.tvEmptyBooks.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    // Buka BookDetailActivity dengan ID buku yang dipilih.
    private fun openBookDetail(bookId: String) {
        val intent = Intent(requireContext(), BookDetailActivity::class.java).apply {
            putExtra(BookDetailActivity.EXTRA_BOOK_ID, bookId)
        }
        startActivity(intent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
