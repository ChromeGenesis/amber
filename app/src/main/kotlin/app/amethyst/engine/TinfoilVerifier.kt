package app.amethyst.engine

import app.amethyst.core.privacy.AttestationResult
import app.amethyst.core.privacy.AttestationVerifier
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Personal fork (ChromeGenesis): Tinfoil's attestation verifier is a Go library bound through
 * gomobile, which forced a Go toolchain and a multi-megabyte AAR just to build the app. We do
 * not use Tinfoil, so the verifier is stubbed out: Tinfoil engines simply never earn the
 * ENCLAVE_VERIFIED label and remain ordinary CLOUD engines.
 */
class TinfoilVerifier(
    @Suppress("UNUSED_PARAMETER") log: MutableStateFlow<List<String>>,
    private val clock: () -> Long = System::currentTimeMillis,
) : AttestationVerifier {

    private val _last = MutableStateFlow<AttestationResult?>(null)
    val last: StateFlow<AttestationResult?> = _last

    override suspend fun verify(baseUrl: String, forceFresh: Boolean): AttestationResult {
        val result = AttestationResult(
            verified = false,
            detail = "Enclave verification is disabled in this build.",
        )
        _last.value = result
        return result
    }
}
