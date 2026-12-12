package dev.abhi.riff

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.abhi.riff.account.Accounts
import dev.abhi.riff.account.AccountsState
import dev.abhi.riff.account.SignInStep
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class AccountViewModel(app: Application) : AndroidViewModel(app) {

    val accounts: StateFlow<AccountsState> = Accounts.state

    private val _signIn = MutableStateFlow<SignInStep?>(null)
    val signIn: StateFlow<SignInStep?> = _signIn.asStateFlow()

    private var signInJob: Job? = null

    fun startSignIn() {
        signInJob?.cancel()
        signInJob = viewModelScope.launch {
            Accounts.signIn { step ->
                _signIn.value = step
                if (step is SignInStep.Done) dev.abhi.riff.library.Library.syncNow()
            }
        }
    }

    fun cancelSignIn() {
        signInJob?.cancel()
        _signIn.value = null
    }

    fun select(id: String) = Accounts.select(id)
    fun remove(id: String) = Accounts.remove(id)
}
