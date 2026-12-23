"""Stand-in for the stdlib ``ssl`` module when Python was built without OpenSSL.

The personal APK leaves Chaquopy's OpenSSL shared libraries out (about 2.2 MB) and prunes
``_ssl``/``_hashlib`` from the Android standard library. Some runtime dependencies still
import ``ssl`` at module scope even when they never open a TLS connection — most notably
Fava's watcher imports ``watchfiles``, which imports ``anyio``, whose sockets module does
``import ssl``. Without this shim that turns into ``ModuleNotFoundError: _ssl`` while Fava
is starting.

When ``_ssl`` is available (desktop runs, tests, and builds with ``beanbook.pythonSsl=true``)
this module does nothing, so the real stdlib module stays in charge. When it is missing, the
shim satisfies import-time lookups (exception classes, enums and type names) and makes any
actual TLS context/socket construction raise a clear ``RuntimeError``. The app's own network
traffic (GitHub sync, updates, plugin downloads) runs in Kotlin/Android's TLS stack and does
not use Python's ``ssl``.
"""

from __future__ import annotations

import importlib.util
import sys
import types

_UNAVAILABLE = "Python TLS/OpenSSL is not bundled in this build"


class _Unavailable:
    def __init__(self, *args, **kwargs):
        raise RuntimeError(_UNAVAILABLE)

    def __getattr__(self, name):
        raise RuntimeError(_UNAVAILABLE)


def _build_module() -> types.ModuleType:
    module = types.ModuleType("ssl")
    module.__doc__ = "Import-only stand-in for ssl in a build without Python OpenSSL."
    module.__file__ = __file__

    class SSLError(OSError):
        pass

    class SSLZeroReturnError(SSLError):
        pass

    class SSLEOFError(SSLError):
        pass

    class SSLSyscallError(SSLError):
        pass

    class SSLWantReadError(SSLError):
        pass

    class SSLWantWriteError(SSLError):
        pass

    class CertificateError(ValueError):
        pass

    class SSLCertVerificationError(SSLError):
        pass

    class SSLContext(_Unavailable):
        pass

    class SSLObject(_Unavailable):
        pass

    class SSLSocket(_Unavailable):
        pass

    class MemoryBIO(_Unavailable):
        pass

    class Purpose:
        CLIENT_AUTH = 0
        SERVER_AUTH = 1

    class VerifyMode:
        CERT_NONE = 0
        CERT_OPTIONAL = 1
        CERT_REQUIRED = 2

    def create_default_context(*args, **kwargs):
        raise RuntimeError(_UNAVAILABLE)

    def __getattr__(name):
        if name.startswith("__") and name.endswith("__"):
            raise AttributeError(name)
        # Constants such as OP_IGNORE_UNEXPECTED_EOF / HAS_SNI / PROTOCOL_* are only
        # consulted on TLS code paths; answering with a benign value keeps import-time
        # feature probes from failing. Unknown classes still raise when instantiated.
        if name.startswith(("OP_", "HAS_", "PROTOCOL_", "CERT_", "ALERT_", "VERIFY_")):
            return 0
        if name == "OPENSSL_VERSION":
            return "no-openssl"
        if name == "OPENSSL_VERSION_INFO":
            return ()
        return _Unavailable

    module.SSLError = SSLError
    module.SSLZeroReturnError = SSLZeroReturnError
    module.SSLEOFError = SSLEOFError
    module.SSLSyscallError = SSLSyscallError
    module.SSLWantReadError = SSLWantReadError
    module.SSLWantWriteError = SSLWantWriteError
    module.CertificateError = CertificateError
    module.SSLCertVerificationError = SSLCertVerificationError
    module.SSLContext = SSLContext
    module.SSLObject = SSLObject
    module.SSLSocket = SSLSocket
    module.MemoryBIO = MemoryBIO
    module.Purpose = Purpose
    module.VerifyMode = VerifyMode
    module.create_default_context = create_default_context
    module.__getattr__ = __getattr__
    return module


def install() -> None:
    """Register the shim as ``ssl`` only if the real ``_ssl`` extension is absent."""
    if "ssl" in sys.modules:
        return
    try:
        if importlib.util.find_spec("_ssl") is not None:
            return
    except (ImportError, ValueError):
        pass
    sys.modules["ssl"] = _build_module()