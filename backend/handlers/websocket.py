import asyncio

from loguru import logger
from datetime import datetime, timezone, timedelta
from aiohttp import web, WSMsgType
import json

from database import db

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


async def websocket_handler(request):
    """Обработчик WebSocket соединений для сигнализации"""
    user_uuid = request.query.get("user", None)
    user = db.get_user_by_uuid(user_uuid)
    username = user["username"]
    room_name = None

    ws = web.WebSocketResponse()
    await ws.prepare(request)

    # Проверяем, был ли пользователь в комнате до разрыва соединения
    previous_room_data = user_last_room.get(user_uuid)

    connections[ws] = {"room": None, "username": username, "user_uuid": user_uuid}
    logger.info(f"✓ Новое WebSocket соединение добавлено в чат: {username}")

    # Отправляем текущие данные по юзерам в комнатах
    await ws.send_json({"type": "user_status_total", "data": rooms_user_statuses})

    # Если пользователь был в комнате не раньше 3 минут, автоматически возвращаем его
    if previous_room_data and previous_room_data.get('time', 0) > get_timestamp_ago(minutes=3):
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

            if connections.get(ws, dict()).get("room"):
                # Уведомляем о выходе комнату
                await broadcast_to_room(
                    room=connections[ws]["room"],
                    message={
                        "type": "peer_left",
                        "peer_uuid": user_uuid,
                        "username": username,
                    },
                    exclude_ws=ws,
                )
            if (
                room_name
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


async def send_to_target(target_uuid, message):
    try:
        target_ws = None
        if target_uuid:
            for conn, info in connections.items():
                if info["user_uuid"] == target_uuid:
                    target_ws = conn
                    break
            logger.info(f"target_ws={target_ws}")
            if target_ws is not None:
                await target_ws.send_json(message)
            else:
                logger.bind(target_uuid=target_uuid, connections=connections).warning(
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
