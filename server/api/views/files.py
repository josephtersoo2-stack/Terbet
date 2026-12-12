from django.core.exceptions import ValidationError as DjangoValidationError
from django.http import FileResponse
from django.shortcuts import get_object_or_404
from drf_spectacular.utils import OpenApiParameter, extend_schema
from rest_framework import status
from rest_framework.parsers import FormParser, MultiPartParser
from rest_framework.permissions import IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import UserPrivateFile
from api.permissions import IsActiveSubscriber, IsOwnerOrStaff
from api.serializers import (
    UserPrivateFileSerializer,
    UserPrivateFileUploadSerializer,
)
from api.services.file_storage import (
    delete_private_file,
    resolve_private_file_path,
    save_private_file,
)


class UserPrivateFileListUploadView(APIView):
    permission_classes = [IsActiveSubscriber]
    parser_classes = [MultiPartParser, FormParser]

    @extend_schema(
        summary="List authenticated user's private files",
        parameters=[
            OpenApiParameter(
                name="category",
                type=str,
                required=False,
                description="Optional category filter (CSV_EXPORT, STRATEGY_BACKUP, DOM_DUMP).",
            ),
        ],
        responses={200: UserPrivateFileSerializer(many=True)},
    )
    def get(self, request):
        queryset = UserPrivateFile.objects.filter(user=request.user).order_by("-created_at")
        category = request.query_params.get("category", "").strip()
        if category:
            queryset = queryset.filter(category=category)
        return Response(
            UserPrivateFileSerializer(queryset, many=True).data,
            status=status.HTTP_200_OK,
        )

    @extend_schema(
        summary="Upload a private per-user file stored outside public_html",
        request=UserPrivateFileUploadSerializer,
        responses={201: UserPrivateFileSerializer},
    )
    def post(self, request):
        serializer = UserPrivateFileUploadSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)

        uploaded_file = serializer.validated_data["file"]
        category = serializer.validated_data["category"]

        try:
            saved = save_private_file(request.user, uploaded_file, category)
        except DjangoValidationError as exc:
            detail = exc.messages[0] if getattr(exc, "messages", None) else str(exc)
            return Response(
                {"code": "INVALID_FILE", "detail": detail},
                status=status.HTTP_400_BAD_REQUEST,
            )

        return Response(
            UserPrivateFileSerializer(saved).data,
            status=status.HTTP_201_CREATED,
        )


class UserPrivateFileDownloadDeleteView(APIView):
    permission_classes = [IsAuthenticated, IsOwnerOrStaff]

    @extend_schema(
        summary="Stream a private per-user file (owner or staff only)",
        responses={200: bytes},
    )
    def get(self, request, file_id):
        file_obj = get_object_or_404(UserPrivateFile, pk=file_id)
        self.check_object_permissions(request, file_obj)

        try:
            disk_path = resolve_private_file_path(file_obj)
        except DjangoValidationError:
            return Response(
                {"code": "INVALID_PATH", "detail": "Stored file path is invalid."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        if not disk_path.exists() or not disk_path.is_file():
            return Response(
                {"code": "FILE_MISSING", "detail": "File content is unavailable."},
                status=status.HTTP_404_NOT_FOUND,
            )

        response = FileResponse(
            disk_path.open("rb"),
            as_attachment=True,
            filename=file_obj.original_filename,
            content_type=file_obj.mime_type,
        )
        response["X-Content-Type-Options"] = "nosniff"
        return response

    @extend_schema(
        summary="Delete a private per-user file (owner or staff only)",
        responses={204: None},
    )
    def delete(self, request, file_id):
        file_obj = get_object_or_404(UserPrivateFile, pk=file_id)
        self.check_object_permissions(request, file_obj)
        delete_private_file(file_obj)
        return Response(status=status.HTTP_204_NO_CONTENT)
