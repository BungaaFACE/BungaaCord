import asyncio

from loguru import logger
from datetime import datetime, timezone, timedelta
from aiohttp import web, WSMsgType
import json

from database import db
from fcm import send_chat_push, send_read_push
from handlers.middlewares import is_browser_origin_allowed

# Хранилище комнат и подключений
rooms = {}  # room_name -> set of WebSocket connections
connections = {}  # ws -> {"room": room_name, "username": username, "user_uuid": user_uuid}
rooms_user_statuses = {}
user_last_room = {}  # user_uuid -> {"room": room_name, "username": username, "time": timestamp} - для восстановления при переподключении
# {"room": {
#   "username": {
#       "user_uuid": user_uuid,
#       "is_mic_muted": is_mic_muted,
#       "is_deafened": is_deafened,
#       "is_streaming": is_streaming
#   }


def get_timestamp_ago(minutes=3):
    return (datetime.now(timezone.utc) - timedelta(minutes=minutes)).timestamp()


def user_has_other_voice_session(user_uuid, exclude_ws=None):
    for conn, info in connections.items():
        if conn == exclude_ws or conn.closed:
            continue
        if info.get("user_uuid") == user_uuid and info.get("room"):
            return True
    return False


async def release_voice_session(target_ws, notify_self=False):
    info = connections.get(target_ws)
    if not info:
        return
    room_name = info.get("room")
    user_uuid = info.get("user_uuid")
    username = info.get("username")
    if not room_name:
        return

    if room_name in rooms and target_ws in rooms[room_name]:
        rooms[room_name].remove(target_ws)
        if not rooms[room_name]:
            del rooms[room_name]

    info["room"] = None
    if room_name in rooms_user_statuses:
        rooms_user_statuses[room_name].pop(username, None)
        if not rooms_user_statuses[room_name]:
            del rooms_user_statuses[room_name]

    await broadcast_to_room(
        room_name,
        {
            "type": "peer_left",
            "peer_uuid": user_uuid,
            "username": username,
        },
        exclude_ws=target_ws,
    )
    await broadcast_to_server(
        {
            "type": "user_status_update",
            "room": f"!{room_name}",
            "user_uuid": user_uuid,
            "username": username,
            "is_mic_muted": False,
            "is_deafened": False,
            "is_streaming": False,
        }
    )
    if notify_self and not target_ws.closed:
        await target_ws.send_json({"type": "voice_replaced", "room": room_name})
    logger.info(f"✓ Сессия {username} снята с голосового канала {room_name}")


async def release_other_voice_sessions(user_uuid, keep_ws):
    for other in list(connections.keys()):
        if other == keep_ws:
            continue
        info = connections.get(other) or {}
        if info.get("user_uuid") == user_uuid and info.get("room"):
            await release_voice_session(other, notify_self=True)


async def websocket_handler(request):
    """Обработчик WebSocket соединений для сигнализации"""
    origin = request.headers.get("Origin")
    if not is_browser_origin_allowed(origin):
        logger.info(f"Rejected WebSocket from origin={origin}")
        return web.Response(status=403, text="Forbidden origin")

    user_uuid = request.query.get("user", None)
    user = db.get_user_by_uuid(user_uuid)
    username = user["username"]
    room_name = None

    ws = web.WebSocketResponse()
    await ws.prepare(request)

    # Проверяем, был ли пользователь в комнате до разрыва соединения
    previous_room_data = user_last_room.get(user_uuid)

    connections[ws] = {"room": None, "username": username, "user_uuid": user_uuid, "chat_visible": False}
    logger.info(f"✓ Новое WebSocket соединение добавлено в чат: {username}")

    # Отправляем текущие данные по юзерам в комнатах
    await ws.send_json({"type": "user_status_total", "data": rooms_user_statuses})

    # Если пользователь был в комнате не раньше 3 минут, автоматически возвращаем его
    if (
        previous_room_data
        and previous_room_data.get('time', 0) > get_timestamp_ago(minutes=3)
        and not user_has_other_voice_session(user_uuid, exclude_ws=ws)
    ):
        room_name = previous_room_data["room"]
        if room_name in rooms:
            logger.info(
                f"🔄 Автовосстановление: пользователь {username} возвращается в комнату {room_name}"
            )

            # Добавляем в комнату
            rooms[room_name].add(ws)
            connections[ws]["room"] = room_name

            # Отправляем подтверждение присоединения
            await ws.send_json({"type": "joined", "room": room_name})

            # Уведомляем других участников о возвращении пользователя
            await broadcast_to_room(
                room_name,
                {"type": "peer_joined", "username": username, "user_uuid": user_uuid},
                exclude_ws=ws,
            )

            # Отправляем пользователю список уже подключенных
            peers_in_room = [
                {
                    "username": connections[conn]["username"],
                    "user_uuid": connections[conn].get("user_uuid", ""),
                }
                for conn in rooms[room_name]
                if conn != ws
            ]
            await ws.send_json({"type": "peers", "peers": peers_in_room})

            # Обновляем статус пользователя
            rooms_user_statuses.setdefault(room_name, {})[username] = {
                "user_uuid": user_uuid,
                "is_mic_muted": False,
                "is_deafened": False,
                "is_streaming": False,
            }

            await broadcast_to_server(
                {
                    "type": "user_status_update",
                    "room": room_name,
                    "user_uuid": user_uuid,
                    "username": username,
                    "is_mic_muted": False,
                    "is_deafened": False,
                    "is_streaming": False,
                }
            )

    try:
        async for msg in ws:
            if msg.type == WSMsgType.TEXT:
                data = json.loads(msg.data)
                message_type = data.get("type")

                if message_type == "pong":
                    continue

                if message_type == "chat_presence":
                    if ws in connections:
                        connections[ws]["chat_visible"] = bool(data.get("visible"))
                    continue

                if message_type == "chat_read":
                    try:
                        last_read_id = int(data.get("last_read_id") or 0)
                    except (TypeError, ValueError):
                        continue
                    if last_read_id > 0:
                        await apply_chat_read(user_uuid, last_read_id, exclude_ws=ws)
                    continue

                logger.info(f"Пришло сообщение типа {message_type}")

                if message_type == "join":
                    # Пользователь присоединяется к комнате (голосовой чат)
                    room_name = data.get("room")
                    if not room_name:
                        continue

                    # Проверяем, существует ли комната в базе данных
                    if not db.voice_room_exists(room_name):
                        await ws.send_json(
                            {
                                "type": "error",
                                "message": f"Комната '{room_name}' не существует",
                            }
                        )
                        logger.info(
                            f"Пользователь {username} пытался присоединиться к несуществующей комнате '{room_name}'"
                        )
                        continue

                    # Один аккаунт может быть в голосе только с одного устройства.
                    await release_other_voice_sessions(user_uuid, keep_ws=ws)

                    # Обновляем информацию о комнате
                    connections[ws]["room"] = room_name
                    logger.info(
                        f"✓ Пользователь {username} присоединился к комнате {room_name}"
                    )

                    # Добавляем в комнату
                    if room_name not in rooms:
                        rooms[room_name] = set()
                    rooms[room_name].add(ws)

                    # Сохраняем состояние комнаты для автовосстановления
                    user_last_room[user_uuid] = {
                        "room": room_name,
                        "username": username,
                        "time": datetime.now(timezone.utc).timestamp()
                    }

                    rooms_user_statuses.setdefault(room_name, {})[username] = {
                        "user_uuid": user_uuid,
                        "is_mic_muted": False,
                        "is_deafened": False,
                        "is_streaming": False,
                    }
                    # Отправляем подтверждение присоединения
                    await ws.send_json({"type": "joined", "room": room_name})

                    # Уведомляем других участников о новом пользователе
                    await broadcast_to_room(
                        room_name,
                        {
                            "type": "peer_joined",
                            "username": username,
                            "user_uuid": user_uuid,
                        },
                        exclude_ws=ws,
                    )

                    # Отправляем новому участнику список уже подключенных
                    peers_in_room = [
                        {
                            "username": connections[conn]["username"],
                            "user_uuid": connections[conn].get("user_uuid", ""),
                        }
                        for conn in rooms[room_name]
                        if conn != ws
                    ]
                    await ws.send_json({"type": "peers", "peers": peers_in_room})

                    await broadcast_to_server(
                        {
                            "type": "user_status_update",
                            "room": room_name,
                            "user_uuid": user_uuid,
                            "username": username,
                            "is_mic_muted": False,
                            "is_deafened": False,
                            "is_streaming": False,
                        }
                    )

                elif message_type == "signal":
                    # Пересылка сигнального сообщения конкретному пиру
                    target_peer = data.get("target")
                    signal_data = data.get("data")

                    await send_to_target(
                        target_uuid=target_peer,
                        message={
                            "type": "signal",
                            "sender": user_uuid,
                            "data": signal_data,
                        },
                        room_name=connections.get(ws, {}).get("room"),
                    )

                elif message_type == "user_status_update":
                    # Обновление статуса пользователя (микрофон/звук)
                    current_room = data.get("room", False)
                    is_mic_muted = data.get("is_mic_muted", False)
                    is_deafened = data.get("is_deafened", False)
                    is_streaming = data.get("is_streaming", False)
                    if current_room != room_name:
                        rooms_user_statuses.get(room_name, dict()).pop(username)
                        room_name = current_room
                    if room_name and rooms_user_statuses.get(room_name, dict()).get(
                        username
                    ):
                        rooms_user_statuses[room_name][username].update(
                            {
                                "is_mic_muted": is_mic_muted,
                                "is_deafened": is_deafened,
                                "is_streaming": is_streaming,
                            }
                        )

                        # Рассылаем статус всем участникам комнаты
                        await broadcast_to_server(
                            {
                                "type": "user_status_update",
                                "room": room_name,
                                "user_uuid": user_uuid,
                                "username": username,
                                "is_mic_muted": is_mic_muted,
                                "is_deafened": is_deafened,
                                "is_streaming": is_streaming,
                            }
                        )

                elif message_type == "screen_share_request":
                    target_peer = data.get("target")
                    logger.info("screen_share_request")

                    await send_to_target(
                        target_uuid=target_peer,
                        message={
                            "type": "screen_share_request",
                            "user_uuid": user_uuid,
                        },
                        room_name=connections.get(ws, {}).get("room"),
                    )

                elif message_type == "screen_share_stop_request":
                    target_peer = data.get("target")
                    logger.info("screen_share_stop_request")

                    await send_to_target(
                        target_uuid=target_peer,
                        message={
                            "type": "screen_share_stop_request",
                            "user_uuid": user_uuid,
                        },
                        room_name=connections.get(ws, {}).get("room"),
                    )

                elif message_type == "screen_share_stop":
                    # Пользователь остановил демонстрацию экрана

                    # Уведомляем всех участников комнаты
                    await broadcast_to_server(
                        {
                            "type": "screen_share_stop",
                            "peer_uuid": user_uuid,
                            "username": username,
                        },
                        exclude_ws=ws,
                    )

                elif message_type == "screen_signal":
                    # Пересылка сигнального сообщения для демонстрации экрана
                    target_peer = data.get("target")
                    signal_data = data.get("data")

                    await send_to_target(
                        target_uuid=target_peer,
                        message={
                            "type": "screen_signal",
                            "sender": user_uuid,
                            "data": signal_data,
                        },
                        room_name=connections.get(ws, {}).get("room"),
                    )

                elif message_type == "chat_message":
                    # Текстовое сообщение чата (глобальный чат, не зависит от комнаты)
                    message_content = data.get("content")
                    message_type_db = data.get("message_type", "text")
                    message_id = data.get("message_id")
                    attachments = data.get("attachments") or []
                    reply_to = data.get("reply_to")
                    try:
                        reply_to = int(reply_to) if reply_to is not None else None
                    except (TypeError, ValueError):
                        reply_to = None
                    if reply_to is not None and not db.get_message_by_id(reply_to):
                        reply_to = None

                    if message_type_db == "mixed":
                        if not isinstance(attachments, list):
                            attachments = []
                        text_content = ""
                        if isinstance(message_content, str):
                            text_content = message_content.strip()
                        has_payload = bool(text_content) or bool(attachments)
                    else:
                        has_payload = bool(message_content)

                    if has_payload:
                        # Получаем информацию о пользователе из БД
                        user = db.get_user_by_uuid(user_uuid)
                        username = user["username"] if user else "Unknown"

                        # Обновляем информацию о пользователе в соединении
                        if ws in connections:
                            connections[ws]["user_uuid"] = user_uuid
                            connections[ws]["username"] = username
                            logger.info(
                                f"✓ Обновлена информация о пользователе: {username}"
                            )

                        broadcast_attachments = []

                        # Для медиа-сообщений не сохраняем в БД, т.к. они уже сохранены при загрузке файла
                        if message_type_db == "media":
                            logger.info(
                                f"Медиа-сообщение получено (уже сохранено при загрузке): {message_content[:50]}..."
                            )
                            stored_message = None
                            if message_id is not None:
                                try:
                                    stored_message = db.get_message_by_id(int(message_id))
                                except (TypeError, ValueError):
                                    stored_message = None
                            if (
                                not stored_message
                                or stored_message.get("user_uuid") != user_uuid
                                or stored_message.get("content") != message_content
                            ):
                                stored_message = db.get_latest_media_message(
                                    message_content, user_uuid
                                )
                            if stored_message:
                                message_id = stored_message["id"]
                                message_datetime = stored_message["datetime"]
                            else:
                                message_id = None
                                message_datetime = datetime.now(timezone.utc).isoformat()
                        elif message_type_db == "mixed":
                            validated_attachments = []
                            for attachment in attachments[:10]:
                                if not isinstance(attachment, dict):
                                    continue
                                media_url = attachment.get("url")
                                media_kind = attachment.get("kind") or attachment.get("type")
                                if media_kind not in ("image", "video"):
                                    continue
                                if not db.media_url_exists(media_url):
                                    logger.info(f"Пропущено недоступное вложение: {media_url}")
                                    continue
                                validated_attachments.append({
                                    "url": media_url,
                                    "kind": media_kind,
                                })

                            if not text_content and not validated_attachments:
                                logger.info("Пустое mixed-сообщение отклонено")
                                continue

                            stored_payload = json.dumps(
                                {
                                    "text": text_content,
                                    "attachments": validated_attachments,
                                },
                                ensure_ascii=False,
                            )
                            try:
                                message_id = db.add_message(
                                    "mixed", stored_payload, user_uuid, reply_to
                                )
                                logger.info(
                                    f"Mixed-сообщение сохранено в БД (ID: {message_id})"
                                )
                            except Exception as e:
                                logger.info(f"Ошибка сохранения mixed-сообщения: {e}")
                                await ws.send_json({
                                    "type": "error",
                                    "message": "Не удалось сохранить сообщение",
                                })
                                continue

                            stored_message = db.get_message_by_id(message_id)
                            message_datetime = (
                                stored_message["datetime"] if stored_message else None
                            )
                            message_content = text_content
                            broadcast_attachments = validated_attachments
                        else:
                            # Для текстовых сообщений сохраняем в БД
                            try:
                                message_id = db.add_message(
                                    message_type_db, message_content, user_uuid, reply_to
                                )
                                logger.info(
                                    f"Сообщение сохранено в БД (ID: {message_id}): {str(message_content)[:50]}..."
                                )
                            except Exception as e:
                                logger.info(f"Ошибка сохранения сообщения: {e}")
                                await ws.send_json({
                                    "type": "error",
                                    "message": "Не удалось сохранить сообщение",
                                })
                                continue

                            stored_message = db.get_message_by_id(message_id)
                            message_datetime = (
                                stored_message["datetime"] if stored_message else None
                            )

                        # Рассылаем сообщение всем подключенным клиентам (глобальный чат)
                        message_to_send = {
                            "type": "chat_message",
                            "id": message_id,
                            "content": message_content,
                            "message_type": message_type_db,
                            "user_uuid": user_uuid,
                            "username": username,
                            "datetime": message_datetime
                            or datetime.now(timezone.utc).isoformat(),
                            "reply_to": reply_to,
                            "reactions": [],
                        }
                        if reply_to is not None:
                            original = db.get_message_by_id(reply_to)
                            if original:
                                original_user = db.get_user_by_uuid(original.get("user_uuid"))
                                preview = original.get("content") or ""
                                if original.get("type") == "mixed":
                                    try:
                                        parsed = json.loads(original.get("content") or "{}")
                                        preview = parsed.get("text") or ""
                                        if not preview and parsed.get("attachments"):
                                            preview = "сообщение с вложением"
                                    except (TypeError, ValueError, json.JSONDecodeError):
                                        preview = original.get("content") or ""
                                elif original.get("type") == "media":
                                    preview = "сообщение с вложением"
                                preview = str(preview).replace("\n", " ").strip()[:80]
                                message_to_send["reply"] = {
                                    "id": original["id"],
                                    "username": original_user["username"] if original_user else original.get("username"),
                                    "content": preview,
                                    "deleted": False,
                                }
                            else:
                                message_to_send["reply"] = {
                                    "id": reply_to,
                                    "username": "Unknown user",
                                    "content": "Deleted message",
                                    "deleted": True,
                                }
                        if broadcast_attachments:
                            message_to_send["attachments"] = broadcast_attachments

                        # Отправляем всем подключенным WebSocket клиентам
                        sent_count = 0
                        for conn in connections:
                            if not conn.closed:
                                try:
                                    await conn.send_json(message_to_send)
                                    sent_count += 1
                                except Exception as e:
                                    logger.info(f"Ошибка отправки сообщения: {e}")

                        logger.info(
                            f"Сообщение отправлено {sent_count}/{len(connections)} клиентам, username: {username}"
                        )
                        push_content = message_content if isinstance(message_content, str) else ""
                        attachment_kinds = []
                        if message_type_db == "mixed":
                            push_content = text_content if isinstance(text_content, str) else ""
                            attachment_kinds = [
                                str(item.get("kind") or "file")
                                for item in broadcast_attachments
                            ]
                        elif message_type_db == "media":
                            push_content = ""
                            media_url = message_content if isinstance(message_content, str) else ""
                            media_ext = media_url.rsplit(".", 1)[-1].lower() if "." in media_url else ""
                            if media_ext in {"mp4", "webm", "ogg", "avi", "mov", "wmv", "flv", "mkv"}:
                                attachment_kinds = ["video"]
                            elif media_url:
                                attachment_kinds = ["image"]
                            else:
                                attachment_kinds = ["file"]
                        if len(push_content) > 500:
                            push_content = push_content[:500]
                        await apply_chat_read(user_uuid, message_id, exclude_ws=ws)
                        skip_uuids = users_viewing_chat()
                        asyncio.get_running_loop().run_in_executor(
                            None,
                            send_chat_push,
                            user_uuid,
                            {
                                "type": "chat_message",
                                "id": message_id,
                                "username": username,
                                "content": push_content,
                                "user_uuid": user_uuid,
                                "attachments": ",".join(attachment_kinds),
                            },
                            skip_uuids,
                        )

                elif message_type == "leave":
                    # Пользователь покидает комнату
                    if ws in connections:
                        room_name = connections[ws]["room"]

                        # Удаляем из комнаты
                        if room_name in rooms and ws in rooms[room_name]:
                            rooms[room_name].remove(ws)
                            if not rooms[room_name]:
                                del rooms[room_name]

                        # Уведомляем других участников
                        if room_name:
                            await broadcast_to_room(
                                room=room_name,
                                message={
                                    "type": "peer_left",
                                    "peer_uuid": user_uuid,
                                    "username": username,
                                },
                                exclude_ws=ws,
                            )
                            await broadcast_to_server(
                                {
                                    "type": "user_status_update",
                                    "room": f"!{room_name}",
                                    "user_uuid": user_uuid,
                                    "username": username,
                                    "is_mic_muted": False,
                                    "is_deafened": False,
                                    "is_streaming": False,
                                }
                            )
                            del rooms_user_statuses[room_name][username]

                        # Сбрасываем комнату в соединении, но сохраняем остальную информацию
                        connections[ws]["room"] = None

                        # Очищаем состояние автовосстановления
                        if user_uuid in user_last_room:
                            del user_last_room[user_uuid]

                        logger.info(
                            f"✓ Пользователь {username} покинул комнату {room_name}"
                        )
                else:
                    logger.info(f"Unrecognized message_type {message_type}")

    except Exception:
        logger.exception("WebSocket error")
    finally:
        # Очистка при отключении
        if ws in connections:
            info = connections.pop(ws)
            room_name = info["room"]
            username = info["username"]

            if room_name in rooms and ws in rooms[room_name]:
                rooms[room_name].remove(ws)
                if not rooms[room_name]:
                    del rooms[room_name]

            if room_name:
                await broadcast_to_room(
                    room=room_name,
                    message={
                        "type": "peer_left",
                        "peer_uuid": user_uuid,
                        "username": username,
                    },
                    exclude_ws=ws,
                )
            if (
                room_name
                and not user_has_other_voice_session(user_uuid)
                and rooms_user_statuses.get(room_name)
                and rooms_user_statuses[room_name].get(username)
            ):
                del rooms_user_statuses[room_name][username]
                await broadcast_to_server(
                    {
                        "type": "user_status_update",
                        "room": f"!{room_name}",
                        "user_uuid": user_uuid,
                        "username": username,
                        "is_mic_muted": False,
                        "is_deafened": False,
                        "is_streaming": False,
                    }
                )

            # ВАЖНО: НЕ очищаем user_last_room здесь!
            # Это позволяет автовосстановить комнату при переподключении
            # user_last_room очищается только при явном leave
            if last_user_status := user_last_room.get(user_uuid):
                last_user_status['time'] = datetime.now(timezone.utc).timestamp()
    return ws


def users_viewing_chat():
    return {
        info.get("user_uuid")
        for info in connections.values()
        if info.get("chat_visible") and info.get("user_uuid")
    }


async def send_to_user_connections(user_uuid, message, exclude_ws=None):
    tasks = [
        asyncio.create_task(conn.send_json(message))
        for conn, info in list(connections.items())
        if conn != exclude_ws and not conn.closed and info.get("user_uuid") == user_uuid
    ]
    if tasks:
        await asyncio.gather(*tasks, return_exceptions=True)


async def apply_chat_read(user_uuid, last_read_id, exclude_ws=None):
    previous = db.get_last_read_id(user_uuid, initialize=False)
    next_id = db.set_last_read_id(user_uuid, last_read_id)
    if next_id <= previous:
        return next_id
    payload = {"type": "chat_read", "last_read_id": next_id}
    await send_to_user_connections(user_uuid, payload, exclude_ws=exclude_ws)
    asyncio.get_running_loop().run_in_executor(None, send_read_push, user_uuid, next_id)
    return next_id


async def broadcast_to_server(message, exclude_ws=None):
    """Отправка сообщения всем, кроме исключенного WebSocket"""
    tasks = [
        asyncio.create_task(conn.send_json(message))
        for conn in connections.keys()
        if conn != exclude_ws and not conn.closed
    ]
    if tasks:
        await asyncio.gather(*tasks, return_exceptions=True)


async def broadcast_to_room(room, message, exclude_ws=None):
    """Отправка сообщения всем в комнате, кроме исключенного WebSocket"""
    if room not in rooms:
        return
    tasks = [
        asyncio.create_task(conn.send_json(message))
        for conn in rooms[room]
        if conn != exclude_ws and not conn.closed
    ]
    if tasks:
        await asyncio.gather(*tasks, return_exceptions=True)


async def send_to_target(target_uuid, message, room_name=None):
    target_ws = None
    try:
        if target_uuid:
            fallback_ws = None
            for conn, info in connections.items():
                if conn.closed or info.get("user_uuid") != target_uuid:
                    continue
                if room_name and info.get("room") == room_name:
                    target_ws = conn
                    break
                if fallback_ws is None:
                    fallback_ws = conn
            if target_ws is None and not room_name:
                target_ws = fallback_ws
            logger.info(f"target_ws={target_ws}")
            if target_ws is not None:
                await target_ws.send_json(message)
            else:
                logger.bind(target_uuid=target_uuid, room_name=room_name).warning(
                    "Target WS not found!"
                )

    except Exception:
        logger.bind(target_uuid=target_uuid, target_ws=target_ws).exception(
            "send_to_target exception"
        )


async def _cleanup_connection(ws):
    pass


async def send_periodic_message():
    """Отправка периодического сообщения всем подключенным WebSocket клиентам"""
    message = {"type": "ping"}
    while True:
        await asyncio.sleep(25)  # Ждем 25 секунд

        # Отправляем сообщение всем подключенным WebSocket клиентам
        for ws in list(connections.keys()):
            if not ws.closed:
                try:
                    await ws.send_json(message)
                    continue
                except Exception as e:
                    logger.info(f"Ошибка отправки периодического сообщения: {e}")
            if ws in connections:
                connections.pop(ws)
