package dev.skye.orcahandy.app

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

/**
 * How Android makes [PrintersViewModel] (MainActivity's `viewModel(factory = PrintersViewModel.Factory)`), out of
 * PrintersViewModel.kt so that file compiles for iOS too: AndroidViewModelFactory is Android's.
 */
private val factory: ViewModelProvider.Factory = viewModelFactory {
    initializer {
        val app = this[ViewModelProvider.AndroidViewModelFactory.APPLICATION_KEY] as OrcaHandyApplication
        PrintersViewModel(app.container)
    }
}

val PrintersViewModel.Companion.Factory: ViewModelProvider.Factory get() = factory
