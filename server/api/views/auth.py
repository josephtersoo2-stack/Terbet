from decimal import Decimal

from django.contrib.auth import authenticate, get_user_model
from django.db import IntegrityError, transaction
from django.utils import timezone
from drf_spectacular.utils import extend_schema
from rest_framework import status
from rest_framework.permissions import AllowAny, IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView
from rest_framework_simplejwt.exceptions import InvalidToken, TokenError
from rest_framework_simplejwt.serializers import TokenRefreshSerializer
from rest_framework_simplejwt.tokens import AccessToken, RefreshToken

from api.models import SubscriptionPlan, UserProfile
from api.serializers import (
    LoginRequestSerializer,
    LoginResponseSerializer,
    RefreshRequestSerializer,
    RefreshResponseSerializer,
    RegisterRequestSerializer,
    SubscriptionSummarySerializer,
    UserDeviceSerializer,
    UserMeResponseSerializer,
)
from api.services.entitlement import (
    DeviceLimitReachedError,
    SeatCapExceededError,
    bind_or_verify_device,
    create_active_subscription,
    issue_offline_grace_token,
)

User = get_user_model()
DEFAULT_TRIAL_DAYS = 7


def _build_user_me_payload(user) -> dict:
    profile, _ = UserProfile.objects.get_or_create(user=user)
    subscription = getattr(user, "subscription", None)
    is_admin = bool(user.is_staff or user.is_superuser)
    if subscription is not None:
        daily_limit = subscription.plan.ai_daily_call_limit
        remaining_quota = profile.remaining_daily_ai_quota(daily_limit)
        sub_payload = SubscriptionSummarySerializer(subscription).data
    elif is_admin:
        daily_limit = 500
        remaining_quota = profile.remaining_daily_ai_quota(daily_limit)
        sub_payload = {
            "plan_name": "Admin",
            "status": "ACTIVE",
            "is_entitled": True,
            "current_period_start": None,
            "current_period_end": None,
            "max_devices": 5,
            "ai_daily_call_limit": daily_limit,
        }
    else:
        daily_limit = 0
        remaining_quota = 0
        sub_payload = None

    devices = user.devices.filter(is_active=True).order_by("-last_active_at")
    return {
        "id": user.pk,
        "username": user.username,
        "email": user.email or "",
        "phone_number": profile.phone_number,
        "is_staff": bool(user.is_staff),
        "is_superuser": bool(user.is_superuser),
        "subscription": sub_payload,
        "devices": UserDeviceSerializer(devices, many=True).data,
        "ai_daily_call_limit": daily_limit,
        "remaining_daily_ai_quota": remaining_quota,
    }


def _resolve_registration_plan() -> SubscriptionPlan:
    plan = (
        SubscriptionPlan.objects.filter(is_active=True)
        .order_by("monthly_price_ngn", "name")
        .first()
    )
    if plan is not None:
        return plan
    plan, _ = SubscriptionPlan.objects.get_or_create(
        name="Starter Trial",
        defaults={
            "monthly_price_ngn": Decimal("0.00"),
            "max_devices": 1,
            "ai_daily_call_limit": 25,
            "daily_usd_cap_per_user": Decimal("0.2500"),
            "is_active": True,
        },
    )
    return plan


class RegisterView(APIView):
    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Self-service subscriber registration with 7-day trial, device binding, and seat-cap check",
        request=RegisterRequestSerializer,
        responses={201: LoginResponseSerializer},
    )
    def post(self, request):
        serializer = RegisterRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        username = data["username"]
        email = data["email"]

        if User.objects.filter(username__iexact=username).exists():
            return Response(
                {
                    "code": "USERNAME_TAKEN",
                    "detail": "That username is already registered. Choose another or sign in.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )
        if User.objects.filter(email__iexact=email).exists():
            return Response(
                {
                    "code": "EMAIL_TAKEN",
                    "detail": "An account with this email already exists. Please sign in instead.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        try:
            with transaction.atomic():
                plan = _resolve_registration_plan()
                user = User.objects.create_user(
                    username=username,
                    email=email,
                    password=data["password"],
                    is_staff=False,
                    is_superuser=False,
                    is_active=True,
                )
                UserProfile.objects.update_or_create(
                    user=user,
                    defaults={"phone_number": data.get("phone_number", "").strip()},
                )
                subscription = create_active_subscription(
                    user=user,
                    plan=plan,
                    days=DEFAULT_TRIAL_DAYS,
                    status="ACTIVE",
                )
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
        except SeatCapExceededError as exc:
            return Response(
                {"code": exc.code, "detail": str(exc)},
                status=status.HTTP_403_FORBIDDEN,
            )
        except IntegrityError:
            return Response(
                {
                    "code": "ACCOUNT_EXISTS",
                    "detail": "That username or email is already registered. Please sign in instead.",
                },
                status=status.HTTP_400_BAD_REQUEST,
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
            status=status.HTTP_201_CREATED,
        )


class LoginView(APIView):
    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Subscriber and staff login with device binding and offline grace token",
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
        elif resolved_username and not User.objects.filter(username=resolved_username).exists():
            matched_user = User.objects.filter(username__iexact=resolved_username).first()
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

        is_admin = bool(user.is_staff or user.is_superuser)
        subscription = getattr(user, "subscription", None)
        if not is_admin and (subscription is None or not subscription.is_entitled):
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
            if is_admin or (subscription is not None and subscription.is_entitled)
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
