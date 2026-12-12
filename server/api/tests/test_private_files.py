from pathlib import Path

from django.core.files.uploadedfile import SimpleUploadedFile
import pytest

from api.models import UserPrivateFile


@pytest.mark.django_db
def test_user_b_receives_403_on_user_a_download_url(
    api_client,
    make_subscriber,
    settings,
    tmp_path,
):
    private_root = tmp_path / "terbet-private-media"
    settings.PRIVATE_MEDIA_ROOT = private_root

    user_a, _ = make_subscriber("file_owner_a")
    user_b, _ = make_subscriber("file_intruder_b")

    csv_bytes = b"timestamp,stake,result,pnl\n1765000000000,100.00,WIN,50.00\n"
    upload = SimpleUploadedFile(
        "ledger_export.csv",
        csv_bytes,
        content_type="text/csv",
    )

    api_client.force_authenticate(user=user_a)
    create_resp = api_client.post(
        "/terbet-api/v1/files/",
        {"file": upload, "category": "CSV_EXPORT"},
        format="multipart",
    )
    assert create_resp.status_code == 201
    meta = create_resp.json()
    download_url = meta["download_url"]
    file_id = meta["id"]

    # Confirm file is confined under PRIVATE_MEDIA_ROOT/users/<user_a.id>/CSV_EXPORT/
    record = UserPrivateFile.objects.get(pk=file_id)
    stored_path = (private_root / record.relative_path).resolve()
    assert stored_path.is_relative_to(private_root.resolve())
    assert stored_path.exists()
    assert f"users/{user_a.pk}/CSV_EXPORT/" in record.relative_path

    # User A can download their own file
    owner_dl = api_client.get(download_url)
    assert owner_dl.status_code == 200
    assert b"".join(owner_dl.streaming_content) == csv_bytes
    assert "attachment" in owner_dl["Content-Disposition"]

    # User B MUST receive 403 Forbidden on User A's download URL and DELETE
    api_client.force_authenticate(user=user_b)
    intruder_dl = api_client.get(download_url)
    assert intruder_dl.status_code == 403

    intruder_del = api_client.delete(download_url)
    assert intruder_del.status_code == 403
    assert UserPrivateFile.objects.filter(pk=file_id).exists()


@pytest.mark.django_db
def test_disallowed_file_extensions_rejected(
    api_client,
    make_subscriber,
    settings,
    tmp_path,
):
    settings.PRIVATE_MEDIA_ROOT = tmp_path / "private_media"
    user, _ = make_subscriber("file_validator")
    api_client.force_authenticate(user=user)

    for bad_name, mime in [
        ("shell.php", "application/x-httpd-php"),
        ("payload.py", "text/x-python"),
        ("xss.html", "text/html"),
        ("dropper.exe", "application/octet-stream"),
    ]:
        bad_file = SimpleUploadedFile(bad_name, b"malicious", content_type=mime)
        resp = api_client.post(
            "/terbet-api/v1/files/",
            {"file": bad_file, "category": "DOM_DUMP"},
            format="multipart",
        )
        assert resp.status_code == 400
    assert UserPrivateFile.objects.filter(user=user).count() == 0


@pytest.mark.django_db
def test_owner_can_list_and_delete_private_file(
    api_client,
    make_subscriber,
    settings,
    tmp_path,
):
    private_root = tmp_path / "private_media"
    settings.PRIVATE_MEDIA_ROOT = private_root

    user, _ = make_subscriber("file_lifecycle")
    api_client.force_authenticate(user=user)

    backup_file = SimpleUploadedFile(
        "strategies.json",
        b'{"strategies": []}',
        content_type="application/json",
    )
    upload_resp = api_client.post(
        "/terbet-api/v1/files/",
        {"file": backup_file, "category": "STRATEGY_BACKUP"},
        format="multipart",
    )
    assert upload_resp.status_code == 201
    file_id = upload_resp.json()["id"]
    download_url = upload_resp.json()["download_url"]
    disk_path = Path(private_root) / UserPrivateFile.objects.get(pk=file_id).relative_path
    assert disk_path.exists()

    list_resp = api_client.get("/terbet-api/v1/files/?category=STRATEGY_BACKUP")
    assert list_resp.status_code == 200
    assert len(list_resp.json()) == 1
    assert list_resp.json()[0]["id"] == file_id

    del_resp = api_client.delete(download_url)
    assert del_resp.status_code == 204
    assert not UserPrivateFile.objects.filter(pk=file_id).exists()
    assert not disk_path.exists()
