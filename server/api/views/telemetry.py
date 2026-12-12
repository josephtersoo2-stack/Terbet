from drf_spectacular.utils import extend_schema
from rest_framework import status
from rest_framework.permissions import IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import SystemException
from api.serializers import (
    SystemExceptionBatchRequestSerializer,
    SystemExceptionInputSerializer,
    SystemExceptionResponseSerializer,
)


class ExceptionIngestView(APIView):
    permission_classes = [IsAuthenticated]

    @extend_schema(
        summary="Ingest single or batched DOM_BREAK, DESYNC, TIMEOUT, and CRASH exceptions",
        request=SystemExceptionBatchRequestSerializer,
        responses={201: SystemExceptionResponseSerializer},
    )
    def post(self, request):
        if isinstance(request.data, dict) and "exceptions" in request.data:
            serializer = SystemExceptionBatchRequestSerializer(data=request.data)
            serializer.is_valid(raise_exception=True)
            items = serializer.validated_data["exceptions"]
        else:
            serializer = SystemExceptionInputSerializer(data=request.data)
            serializer.is_valid(raise_exception=True)
            items = [serializer.validated_data]

        records = [
            SystemException(user=request.user, **item)
            for item in items
        ]
        created = SystemException.objects.bulk_create(records)
        return Response(
            {
                "ingested": len(created),
                "ids": [str(obj.id) for obj in created],
            },
            status=status.HTTP_201_CREATED,
        )
