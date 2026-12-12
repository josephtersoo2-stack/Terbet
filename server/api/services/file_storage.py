import hashlib
import os
from pathlib import Path
import uuid

from django.conf import settings
from django.core.exceptions import ValidationError

from api.models import UserPrivateFile

ALLOWED_EXTENSIONS_TO_MIME: dict[str, set[str]] = {
    ".csv": {"text/csv", "application/csv", "text/plain"},
    ".json": {"application/json", "text/json"},
    ".enc": {"application/octet-stream"},
    ".txt": {"text/plain"},
}

CANONICAL_MIME_BY_EXTENSION: dict[str, str] = {
    ".csv": "text/csv",
    ".json": "application/json",
    ".enc": "application/octet-stream",
    ".txt": "text/plain",
}

ALLOWED_CATEGORIES = {choice[0] for choice in UserPrivateFile.CATEGORY_CHOICES}


def get_private_media_root() -> Path:
    root = Path(settings.PRIVATE_MEDIA_ROOT).resolve()
    root.mkdir(parents=True, exist_ok=True)
    return root


def _ensure_confined(base_root: Path, candidate: Path) -> Path:
    resolved_root = base_root.resolve()
    resolved_candidate = candidate.resolve()
    if not resolved_candidate.is_relative_to(resolved_root):
        raise ValidationError("Resolved file path escapes PRIVATE_MEDIA_ROOT.")
    return resolved_candidate


def sanitize_original_filename(filename: str) -> str:
    clean_name = os.path.basename((filename or "").replace("\\", "/")).strip()
    if not clean_name or clean_name in (".", ".."):
        raise ValidationError("A valid filename is required.")
    return clean_name[:255]


def validate_upload(uploaded_file, category: str) -> tuple[str, str, str]:
    if category not in ALLOWED_CATEGORIES:
        raise ValidationError("Unsupported file category.")

    clean_name = sanitize_original_filename(getattr(uploaded_file, "name", ""))
    ext = Path(clean_name).suffix.lower()
    if ext not in ALLOWED_EXTENSIONS_TO_MIME:
        raise ValidationError(
            "File extension not permitted. Allowed extensions: .csv, .json, .enc, .txt."
        )

    max_bytes = int(getattr(settings, "MAX_UPLOAD_SIZE_BYTES", 10 * 1024 * 1024))
    file_size = getattr(uploaded_file, "size", None)
    if file_size is not None and file_size > max_bytes:
        raise ValidationError(
            f"File exceeds maximum allowed size of {max_bytes // (1024 * 1024)} MB."
        )

    raw_content_type = (
        (getattr(uploaded_file, "content_type", "") or "").split(";")[0].strip().lower()
    )
    allowed_mimes = ALLOWED_EXTENSIONS_TO_MIME[ext]
    if raw_content_type and raw_content_type not in allowed_mimes:
        raise ValidationError(
            f"MIME type '{raw_content_type}' is not allowed for '{ext}' files."
        )

    canonical_mime = CANONICAL_MIME_BY_EXTENSION[ext]
    return clean_name, ext, canonical_mime


def save_private_file(user, uploaded_file, category: str) -> UserPrivateFile:
    clean_name, ext, canonical_mime = validate_upload(uploaded_file, category)
    max_bytes = int(getattr(settings, "MAX_UPLOAD_SIZE_BYTES", 10 * 1024 * 1024))

    file_id = uuid.uuid4()
    base_root = get_private_media_root()
    relative_path = Path("users") / str(user.pk) / category / f"{file_id}{ext}"
    destination = _ensure_confined(base_root, base_root / relative_path)
    destination.parent.mkdir(parents=True, exist_ok=True)

    hasher = hashlib.sha256()
    written_bytes = 0
    try:
        with destination.open("wb") as out_fp:
            for chunk in uploaded_file.chunks():
                written_bytes += len(chunk)
                if written_bytes > max_bytes:
                    raise ValidationError(
                        f"File exceeds maximum allowed size of {max_bytes // (1024 * 1024)} MB."
                    )
                hasher.update(chunk)
                out_fp.write(chunk)
    except Exception:
        if destination.exists():
            destination.unlink(missing_ok=True)
        raise

    return UserPrivateFile.objects.create(
        id=file_id,
        user=user,
        category=category,
        original_filename=clean_name,
        relative_path=relative_path.as_posix(),
        mime_type=canonical_mime,
        size_bytes=written_bytes,
        sha256=hasher.hexdigest(),
    )


def resolve_private_file_path(file_obj: UserPrivateFile) -> Path:
    base_root = get_private_media_root()
    candidate = base_root / file_obj.relative_path
    return _ensure_confined(base_root, candidate)


def delete_private_file(file_obj: UserPrivateFile) -> None:
    try:
        path = resolve_private_file_path(file_obj)
        if path.exists() and path.is_file():
            path.unlink()
    finally:
        file_obj.delete()
