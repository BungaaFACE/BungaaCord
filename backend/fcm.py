import os
from loguru import logger

from config import FIREBASE_CREDENTIALS
from database import db

_initialized = False


def init_fcm() -> bool:
    global _initialized
    if _initialized:
        return True
    if not FIREBASE_CREDENTIALS or not os.path.isfile(FIREBASE_CREDENTIALS):
        logger.info("Firebase credentials are missing, push notifications are disabled")
        return False
    try:
        import firebase_admin
        from firebase_admin import credentials

        if not firebase_admin._apps:
            firebase_admin.initialize_app(credentials.Certificate(FIREBASE_CREDENTIALS))
        _initialized = True
        logger.info("Firebase Cloud Messaging initialized")
        return True
    except Exception:
        logger.exception("Failed to initialize Firebase Cloud Messaging")
        return False


def _payload_data(payload: dict) -> dict:
    reserved_keys = {"from", "message_type", "collapse_key"}
    return {
        key: "" if value is None else str(value)
        for key, value in payload.items()
        if key not in reserved_keys and not str(key).startswith(("google.", "gcm."))
    }


def _send_data_push(tokens: list[str], payload: dict) -> None:
    if not tokens:
        return
    if not FIREBASE_CREDENTIALS or not os.path.isfile(FIREBASE_CREDENTIALS):
        return
    if not init_fcm():
        return

    from firebase_admin import messaging

    data = _payload_data(payload)
    stale_tokens = []
    for token in tokens:
        try:
            messaging.send(
                messaging.Message(
                    data=data,
                    token=token,
                    android=messaging.AndroidConfig(priority="high"),
                )
            )
        except messaging.UnregisteredError:
            stale_tokens.append(token)
        except Exception:
            logger.exception("Failed to send FCM message")

    if stale_tokens:
        db.delete_push_tokens(stale_tokens)


def send_chat_push(sender_uuid: str, payload: dict, skip_uuids=None) -> None:
    if not FIREBASE_CREDENTIALS or not os.path.isfile(FIREBASE_CREDENTIALS):
        return
    if not init_fcm():
        return

    skip = set(skip_uuids or [])
    skip.add(sender_uuid)
    try:
        message_id = int(payload.get("id") or 0)
    except (TypeError, ValueError):
        message_id = 0

    tokens = []
    for row in db.get_push_token_rows():
        user_uuid = row.get("user_uuid")
        if not user_uuid or user_uuid in skip:
            continue
        if message_id and db.get_last_read_id(user_uuid) >= message_id:
            continue
        tokens.append(row["token"])
    _send_data_push(tokens, payload)


def send_read_push(user_uuid: str, last_read_id: int) -> None:
    if not user_uuid:
        return
    tokens = db.get_push_tokens_for_user(user_uuid)
    _send_data_push(
        tokens,
        {
            "type": "chat_read",
            "last_read_id": last_read_id,
        },
    )
