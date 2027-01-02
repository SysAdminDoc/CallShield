#!/usr/bin/env python3
"""Seal and open community reports and the pending ledger.

The report Worker commits every community report to `data/reports/` in this
public repository, and anyone can report any number. So the Worker seals each
report before it's committed, and the merge keeps the numbers still short of
the quorum in a sealed ledger. Only the maintainer's private key opens either.

The format is an envelope around the JSON text:

    {"sealed": 1, "alg": "RSA-OAEP-256+A256GCM", "key_id": "<16 hex>",
     "reported_at": "<ISO time>", "wrapped_key": "<base64>", "iv": "<base64>",
     "data": "<base64>"}

`data` is the JSON encrypted with AES-256-GCM under a fresh key and 12-byte IV
(the 16-byte tag at its end), `wrapped_key` is that AES key encrypted with
RSA-OAEP (SHA-256, MGF1 SHA-256) under a 3072-bit RSA public key, and `key_id`
is the first 16 hex digits of SHA-256 over the public key's SPKI DER. Only
`reported_at` is in the clear, because the weekly liveness check ages the queue
by it without the key. worker/community-reports-worker.js is the other half.

The pending ledger's envelope also says `"zip": "deflate"`: its JSON is
compressed before it's encrypted, since the ledger is megabytes of text and
every data run commits it again. The Worker's reports never carry that field,
and an envelope without it opens as before.

The public key sits in data/report-seal-public.txt, the private key outside
the repository: `--seal-key <path>`, else CALLSHIELD_REPORT_SEAL_KEY (a path),
else ~/.callshield/report-seal-private.pem.

    py -3.11 scripts/report_seal.py keygen --out-private ~/.callshield/report-seal-private.pem
    py -3.11 scripts/report_seal.py public --seal-key <path>
    py -3.11 scripts/report_seal.py reseal --old-key <path> --new-key <path>

keygen prints the two lines data/report-seal-public.txt holds. `public` prints
them again from the private key. `reseal` moves the queue and the ledger to a
new key.

`cryptography` is imported only where a key is used: the liveness check, which
the weekly workflow runs without the pipeline's packages, needs only
is_sealed().
"""

from __future__ import annotations

import argparse
import base64
import binascii
import hashlib
import json
import os
import sys
import zlib
from pathlib import Path
from typing import Any

from pipeline_io import atomic_write_json

SEAL_ALGORITHM = "RSA-OAEP-256+A256GCM"
ZIP_DEFLATE = "deflate"
KEY_BITS = 3072
KEY_ENV = "CALLSHIELD_REPORT_SEAL_KEY"
DEFAULT_PRIVATE_KEY = Path.home() / ".callshield" / "report-seal-private.pem"
PUBLIC_KEY_FILENAME = "report-seal-public.txt"
PENDING_FILENAME = "community_pending.sealed.json"
LEGACY_PENDING_FILENAME = "community_pending.json"


class SealError(Exception):
    """A key problem: no key, the wrong key, or a key file that can't be used.

    Not a ValueError, so a reader's handler for one unreadable file never
    swallows it. A sealed queue needs the key, or the run stops.
    """


class SealKeyMissing(SealError):
    """No private or public key where one was looked for."""


class SealKeyMismatch(SealError):
    """A file sealed with another key than the one loaded."""


class SealedFileError(ValueError):
    """A sealed file the right key can't open: damaged or not an envelope."""


def is_sealed(payload: object) -> bool:
    """True for a sealed envelope (needs no key)."""
    return isinstance(payload, dict) and type(payload.get("sealed")) is int and payload["sealed"] == 1


def _b64(raw: bytes) -> str:
    return base64.b64encode(raw).decode("ascii")


def _unb64(value: object, field: str) -> bytes:
    if not isinstance(value, str) or not value:
        raise SealedFileError(f"the envelope has no {field}")
    try:
        return base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as error:
        raise SealedFileError(f"the envelope's {field} isn't base64") from error


def spki_der(public_key: Any) -> bytes:
    from cryptography.hazmat.primitives import serialization

    return public_key.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def key_id_for(public_key: Any) -> str:
    """The first 16 hex digits of SHA-256 over the key's SPKI DER, as the Worker computes it."""
    return hashlib.sha256(spki_der(public_key)).hexdigest()[:16]


def _require_rsa(key: Any, where: str) -> None:
    from cryptography.hazmat.primitives.asymmetric import rsa

    if not isinstance(key, (rsa.RSAPublicKey, rsa.RSAPrivateKey)):
        raise SealError(f"{where} isn't an RSA key")
    if key.key_size < KEY_BITS:
        raise SealError(f"{where} is a {key.key_size}-bit key, under {KEY_BITS}")


def public_key_from_base64(text: str, where: str = "the public key") -> Any:
    from cryptography.hazmat.primitives import serialization

    try:
        key = serialization.load_der_public_key(base64.b64decode("".join(text.split()), validate=True))
    except (binascii.Error, ValueError) as error:
        raise SealError(f"{where} isn't a base64 SPKI public key") from error
    _require_rsa(key, where)
    return key


def public_key_lines(public_key: Any) -> str:
    """The text of data/report-seal-public.txt for this key."""
    return f"key_id: {key_id_for(public_key)}\npublic_key: {_b64(spki_der(public_key))}\n"


def read_public_key_file(path: Path) -> tuple[Any, str]:
    """The public key and key_id from data/report-seal-public.txt."""
    path = Path(path)
    try:
        lines = path.read_text(encoding="utf-8").splitlines()
    except FileNotFoundError:
        raise SealKeyMissing(f"there's no public key at {path}. Run `report_seal.py keygen` and save what it prints there") from None
    fields = {}
    for line in lines:
        line = line.strip()
        if line and not line.startswith("#") and ":" in line:
            name, value = line.split(":", 1)
            fields[name.strip()] = value.strip()
    if not fields.get("public_key"):
        raise SealKeyMissing(f"{path} holds no public key yet. Run `report_seal.py keygen` and save what it prints there")
    key = public_key_from_base64(fields["public_key"], str(path))
    key_id = key_id_for(key)
    if fields.get("key_id") and fields["key_id"] != key_id:
        raise SealError(f"{path} says key_id {fields['key_id']}, but its public key is {key_id}")
    return key, key_id


def seal(obj: Any, public_key: Any, reported_at: str | None = None, compress: bool = False) -> dict:
    """Seal `obj` as JSON, deflated first with `compress`. `reported_at` (else obj's own, when it has one) stays in the clear."""
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    if reported_at is None and isinstance(obj, dict) and isinstance(obj.get("reported_at"), str):
        reported_at = obj["reported_at"]
    raw_key = os.urandom(32)
    iv = os.urandom(12)
    text = json.dumps(obj, indent=2).encode("utf-8")
    data = AESGCM(raw_key).encrypt(iv, zlib.compress(text, 9) if compress else text, None)
    wrapped = public_key.encrypt(
        raw_key, padding.OAEP(mgf=padding.MGF1(algorithm=hashes.SHA256()), algorithm=hashes.SHA256(), label=None)
    )
    envelope: dict[str, Any] = {"sealed": 1, "alg": SEAL_ALGORITHM, "key_id": key_id_for(public_key)}
    if compress:
        envelope["zip"] = ZIP_DEFLATE
    if reported_at is not None:
        envelope["reported_at"] = reported_at
    envelope.update(wrapped_key=_b64(wrapped), iv=_b64(iv), data=_b64(data))
    return envelope


def open_report(envelope: dict, private_key: Any) -> dict:
    """Open a sealed envelope. A key_id that isn't the loaded key's raises SealKeyMismatch naming it."""
    from cryptography.exceptions import InvalidTag
    from cryptography.hazmat.primitives import hashes
    from cryptography.hazmat.primitives.asymmetric import padding
    from cryptography.hazmat.primitives.ciphers.aead import AESGCM

    if not is_sealed(envelope):
        raise SealedFileError("not a sealed envelope")
    if envelope.get("alg") != SEAL_ALGORITHM:
        raise SealedFileError(f"unknown seal algorithm {envelope.get('alg')!r}")
    if envelope.get("zip") not in (None, ZIP_DEFLATE):
        raise SealedFileError(f"unknown seal compression {envelope.get('zip')!r}")
    mine = key_id_for(private_key.public_key())
    if envelope.get("key_id") != mine:
        raise SealKeyMismatch(f"sealed with key_id {envelope.get('key_id')}, and the private key loaded is {mine}")
    wrapped = _unb64(envelope.get("wrapped_key"), "wrapped_key")
    iv = _unb64(envelope.get("iv"), "iv")
    data = _unb64(envelope.get("data"), "data")
    if len(iv) != 12:
        raise SealedFileError("the envelope's iv isn't 12 bytes")
    try:
        raw_key = private_key.decrypt(
            wrapped, padding.OAEP(mgf=padding.MGF1(algorithm=hashes.SHA256()), algorithm=hashes.SHA256(), label=None)
        )
        text = AESGCM(raw_key).decrypt(iv, data, None)
    except (ValueError, InvalidTag) as error:
        raise SealedFileError("the envelope doesn't open with its key (damaged or altered)") from error
    try:
        if envelope.get("zip"):
            text = zlib.decompress(text)
        payload = json.loads(text.decode("utf-8"))
    except zlib.error as error:
        raise SealedFileError("the sealed text doesn't decompress") from error
    except (UnicodeDecodeError, ValueError) as error:
        raise SealedFileError("the sealed text isn't JSON") from error
    if not isinstance(payload, dict):
        raise SealedFileError("the sealed JSON isn't an object")
    return payload


def private_key_path(path: str | os.PathLike | None = None) -> Path:
    """Where the private key is looked for: the given path, else CALLSHIELD_REPORT_SEAL_KEY, else the default."""
    if path:
        return Path(path).expanduser()
    if os.environ.get(KEY_ENV):
        return Path(os.environ[KEY_ENV]).expanduser()
    return DEFAULT_PRIVATE_KEY


def load_private_key(path: str | os.PathLike | None = None) -> Any:
    from cryptography.hazmat.primitives import serialization

    resolved = private_key_path(path)
    try:
        pem = resolved.read_bytes()
    except FileNotFoundError:
        raise SealKeyMissing(
            f"there's no private key at {resolved} (pass --seal-key <path> or set {KEY_ENV})"
        ) from None
    except OSError as error:
        raise SealError(f"the private key at {resolved} can't be read: {error}") from error
    try:
        key = serialization.load_pem_private_key(pem, password=None)
    except (TypeError, ValueError) as error:
        raise SealError(f"{resolved} isn't an unencrypted PEM private key") from error
    _require_rsa(key, str(resolved))
    return key


class ReportOpener:
    """Reads report and ledger files, opening sealed ones with a key loaded on first need."""

    def __init__(self, key_path: str | os.PathLike | None = None):
        self.key_path = key_path
        self._key = None

    @property
    def key(self) -> Any:
        if self._key is None:
            self._key = load_private_key(self.key_path)
        return self._key

    def key_if_available(self) -> Any:
        """The private key, or None when there's none where it's looked for."""
        try:
            return self.key
        except SealKeyMissing:
            return None

    @property
    def key_id(self) -> str | None:
        """The loaded key's id, or None when no key has been loaded."""
        return None if self._key is None else key_id_for(self._key.public_key())

    def open(self, payload: Any, source: str = "") -> Any:
        """The payload itself when it's plain, its contents when it's sealed."""
        if not is_sealed(payload):
            return payload
        name = source or "a sealed file"
        try:
            key = self.key
        except SealKeyMissing as error:
            raise SealKeyMissing(f"{name} is sealed and {error}") from None
        try:
            return open_report(payload, key)
        except SealKeyMismatch as error:
            raise SealKeyMismatch(f"{name} was {error}") from None

    def read(self, path: Path) -> dict:
        """One report file as a dict. A file that isn't a JSON object, or a damaged seal, raises ValueError."""
        path = Path(path)
        payload = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(payload, dict):
            raise ValueError("the report isn't a JSON object")
        return self.open(payload, path.name)


def read_pending_ledger(data_dir: Path, opener: ReportOpener) -> dict | None:
    """The pending ledger: the sealed file when there is one, else a plain one from before sealing, else None."""
    sealed = Path(data_dir) / PENDING_FILENAME
    if sealed.exists():
        payload = json.loads(sealed.read_text(encoding="utf-8"))
        if not is_sealed(payload):
            raise SealedFileError(f"{sealed.name} isn't sealed")
        return opener.open(payload, sealed.name)
    plain = Path(data_dir) / LEGACY_PENDING_FILENAME
    if plain.exists():
        return json.loads(plain.read_text(encoding="utf-8"))
    return None


def write_pending_ledger(data_dir: Path, payload: dict, public_key: Any) -> bool:
    """Seal and write the pending ledger, then remove a plain one. True when a plain one was removed."""
    atomic_write_json(Path(data_dir) / PENDING_FILENAME, seal(payload, public_key, compress=True))
    plain = Path(data_dir) / LEGACY_PENDING_FILENAME
    if plain.exists():
        plain.unlink()
        return True
    return False


def reseal(data_dir: Path, old_key: Any, new_key: Any) -> tuple[int, int]:
    """Move every sealed report and the pending ledger from `old_key` to `new_key`.

    Everything is opened before anything is written, so a file neither key opens
    stops it with nothing changed. A file already under the new key is left as it
    is, which lets a run that was cut off start over. Returns how many files were
    resealed and how many were under the new key before.
    """
    data_dir = Path(data_dir)
    new_public = new_key.public_key()
    old_id, new_id = key_id_for(old_key.public_key()), key_id_for(new_public)
    if old_id == new_id:
        raise SealError(f"the old key and the new one are the same key ({old_id})")
    waiting: list[tuple[Path, dict]] = []
    done = 0
    for path in [*sorted((data_dir / "reports").glob("*.json")), data_dir / PENDING_FILENAME]:
        if not path.exists():
            continue
        try:
            envelope = json.loads(path.read_text(encoding="utf-8"))
            if not is_sealed(envelope):
                continue
            if envelope.get("key_id") == new_id:
                open_report(envelope, new_key)
                done += 1
                continue
            payload = open_report(envelope, old_key)
        except (SealKeyMismatch, ValueError) as error:
            raise SealError(f"{path.name}: {error}. Nothing was changed") from error
        fresh = seal(payload, new_public, reported_at=envelope.get("reported_at"), compress=bool(envelope.get("zip")))
        if open_report(fresh, new_key) != payload:
            raise SealError(f"{path.name} didn't come back the same under the new key. Nothing was changed")
        waiting.append((path, fresh))
    for path, fresh in waiting:
        atomic_write_json(path, fresh)
    return len(waiting), done


def keygen(out_private: Path) -> str:
    """Write a new private key to `out_private` (never over a file) and return the public key lines."""
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import rsa

    out_private = Path(out_private).expanduser()
    if out_private.exists():
        raise SealError(f"{out_private} already exists. A new key would orphan every report sealed with the old one")
    out_private.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    key = rsa.generate_private_key(public_exponent=65537, key_size=KEY_BITS)
    pem = key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8, serialization.NoEncryption()
    )
    # O_EXCL: a file that appeared since the check above is never overwritten.
    descriptor = os.open(out_private, os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_BINARY", 0), 0o600)
    with os.fdopen(descriptor, "wb") as handle:
        handle.write(pem)
    try:
        os.chmod(out_private, 0o600)
    except OSError:
        pass
    return public_key_lines(key.public_key())


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Make or show the community report seal key.")
    commands = parser.add_subparsers(dest="command", required=True)
    make = commands.add_parser("keygen", help="write a new 3072-bit private key and print its public key")
    make.add_argument("--out-private", required=True, help="where the private key goes (PKCS#8 PEM, mode 0600)")
    show = commands.add_parser("public", help="print the public key lines for a private key")
    show.add_argument("--seal-key", help=f"the private key (default: {KEY_ENV}, else {DEFAULT_PRIVATE_KEY})")
    move = commands.add_parser("reseal", help="move every sealed report and the pending ledger to a new key")
    move.add_argument("--old-key", required=True, help="the private key they're sealed with now")
    move.add_argument("--new-key", required=True, help="the private key they should open with")
    move.add_argument("--data-dir", default=Path(__file__).resolve().parent.parent / "data", type=Path, help="the data folder")
    args = parser.parse_args(argv)
    try:
        if args.command == "keygen":
            print(keygen(Path(args.out_private)), end="")
        elif args.command == "reseal":
            moved, before = reseal(args.data_dir, load_private_key(args.old_key), load_private_key(args.new_key))
            print(f"Resealed {moved} files. {before} were under the new key already.")
        else:
            print(public_key_lines(load_private_key(args.seal_key).public_key()), end="")
    except SealError as error:
        print(f"ERROR: {error}", file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    sys.exit(main())
