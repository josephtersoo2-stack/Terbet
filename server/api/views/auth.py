from django.contrib.auth import authenticate, get_user_model
from django.utils import timezone
from drf_spectacular.utils import extend_schema
from rest_framework import status
from rest_framework.permissions import AllowAny, IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView
from rest_framework_simplejwt.exceptions import InvalidToken, TokenError
from rest_framework_simplejwt.serializers import TokenRefreshSerializer
from rest_framework_simplejwt.tokens import AccessToken, RefreshToken

from api.models import UserProfile
from api.permissions import HasValidProvisioningKey
from api.serializers import (
    LoginRequestSerializer,
    LoginResponseSerializer,
    RefreshRequestSerializer,
    RefreshResponseSerializer,
    SubscriptionSummarySerializer,
    UserDeviceSerializer,
    UserMeResponseSerializer,
)
from api.services.entitlement import (
    DeviceLimitReachedError,
    bind_or_verify_device,
    issue_offline_grace_token,
)

User = get_user_model()


def _build_user_me_payload(user) -> dict:
    profile, _ = UserProfile.objects.get_or_create(user=user)
    subscription = getattr(user, "subscription", None)
    daily_limit = subscription.plan.ai_daily_call_limit if subscription else 0
    remaining_quota = profile.remaining_daily_ai_quota(daily_limit) if subscription else 0
    devices = user.devices.filter(is_active=True).order_by("-last_active_at")
    return {
        "id": user.pk,
        "username": user.username,
        "email": user.email or "",
        "phone_number": profile.phone_number,
        "is_staff": bool(user.is_staff),
        "is_superuser": bool(user.is_superuser),
        "subscription": (
            SubscriptionSummarySerializer(subscription).data if subscription else None
        ),
        "devices": UserDeviceSerializer(devices, many=True).data,
        "ai_daily_call_limit": daily_limit,
        "remaining_daily_ai_quota": remaining_quota,
    }


class LoginView(APIView):
    permission_classes = [AllowAny, HasValidProvisioningKey]
    authentication_classes = []

    @extend_schema(
        summary="Subscriber login with device binding and offline grace token",
        request=LoginRequestSerializer,
        responses={200: LoginResponseSerializer},
    )
    def post(self, request):
        serializer = LoginRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        raw_username = data["username"]
        raw_email = data["email"]
        resolved_username = raw_username

        if not resolved_username and raw_email:
            matched_user = User.objects.filter(email__iexact=raw_email).first()
            resolved_username = matched_user.username if matched_user else ""
        elif "@" in resolved_username and not User.objects.filter(username=resolved_username).exists():
            matched_user = User.objects.filter(email__iexact=resolved_username).first()
            if matched_user:
                resolved_username = matched_user.username

        user = authenticate(
            request=request,
            username=resolved_username,
            password=data["password"],
        )
        if user is None or not user.is_active:
            return Response(
                {
                    "code": "INVALID_CREDENTIALS",
                    "detail": "Invalid username/email or password.",
                },
                status=status.HTTP_401_UNAUTHORIZED,
            )

        subscription = getattr(user, "subscription", None)
        if subscription is None or not subscription.is_entitled:
            return Response(
                {
                    "code": "SUBSCRIPTION_REQUIRED",
                    "detail": "An active TerBet subscription is required to log in.",
                },
                status=status.HTTP_403_FORBIDDEN,
            )

        try:
            bind_or_verify_device(
                user=user,
                device_uuid=data["device_uuid"],
                meta={
                    "device_model": data.get("device_model", ""),
                    "android_version": data.get("android_version", ""),
                    "app_version_code": data.get("app_version_code", 1),
                },
                subscription=subscription,
            )
        except DeviceLimitReachedError as exc:
            return Response(
                {"code": exc.code, "detail": str(exc)},
                status=status.HTTP_403_FORBIDDEN,
            )

        refresh_token = RefreshToken.for_user(user)
        user.last_login = timezone.now()
        user.save(update_fields=["last_login"])

        offline_token = issue_offline_grace_token(user, subscription)
        return Response(
            {
                "access": str(refresh_token.access_token),
                "refresh": str(refresh_token),
                "offline_entitlement_token": offline_token,
                "user": _build_user_me_payload(user),
            },
            status=status.HTTP_200_OK,
        )


class RefreshView(APIView):
    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Rotate JWT refresh token and re-issue 24h offline entitlement token",
        request=RefreshRequestSerializer,
        responses={200: RefreshResponseSerializer},
    )
    def post(self, request):
        serializer = TokenRefreshSerializer(data=request.data)
        try:
            serializer.is_valid(raise_exception=True)
        except (TokenError, InvalidToken) as exc:
            detail = str(exc.args[0]) if exc.args else "Token is invalid or expired."
            return Response(
                {"code": "TOKEN_INVALID", "detail": detail},
                status=status.HTTP_401_UNAUTHORIZED,
            )

        validated = serializer.validated_data
        access_token = AccessToken(validated["access"])
        user_id = access_token.get("user_id")
        user = User.objects.filter(pk=user_id, is_active=True).first()
        if user is None:
            return Response(
                {"code": "USER_INACTIVE", "detail": "User account is inactive."},
                status=status.HTTP_401_UNAUTHORIZED,
            )

        subscription = getattr(user, "subscription", None)
        is_admin = bool(user.is_staff or user.is_superuser)
        if not is_admin and (subscription is None or not subscription.is_entitled):
            return Response(
                {
                    "code": "SUBSCRIPTION_REQUIRED",
                    "detail": "Subscription is expired or suspended.",
                },
                status=status.HTTP_403_FORBIDDEN,
            )

        offline_token = (
            issue_offline_grace_token(user, subscription)
            if subscription is not None and subscription.is_entitled
            else ""
        )
        response_payload = {
            "access": validated["access"],
            "offline_entitlement_token": offline_token,
        }
        if "refresh" in validated:
            response_payload["refresh"] = validated["refresh"]

        return Response(response_payload, status=status.HTTP_200_OK)


class MeView(APIView):
    permission_classes = [IsAuthenticated]

    @extend_schema(
        summary="Return authenticated user profile, subscription, devices, and AI quota",
        responses={200: UserMeResponseSerializer},
    )
    def get(self, request):
        return Response(_build_user_me_payload(request.user), status=status.HTTP_200_OK)
