import base64
from datetime import datetime
import hashlib
import hmac
import io
import json
import os
import time
import aiohttp
from aiohttp import web
from config import CURRENT_DIR, MAX_REACTIONS_PER_USER_PER_MESSAGE, MAX_UPLOAD_SIZE, TURN_SECRET_KEY
from database import db
from handlers.websocket import apply_chat_read, broadcast_to_server
from PIL import Image


SKIN_TONE_CODEPOINTS = frozenset(range(0x1F3FB, 0x1F400))
EMOJI_TEST_FILE = os.path.join(CURRENT_DIR, 'emoji_data', 'emoji-test.txt')


def _load_allowed_reactions():
    if not os.path.isfile(EMOJI_TEST_FILE):
        raise FileNotFoundError(f'Emoji test data not found: {EMOJI_TEST_FILE}')

    reactions = []
    seen = set()
    with open(EMOJI_TEST_FILE, encoding='utf-8') as emoji_file:
        for raw_line in emoji_file:
            line = raw_line.strip()
            if not line or line.startswith('#') or '; fully-qualified' not in line:
                continue
            codepoints = line.split(';', 1)[0].split()
            emoji = ''.join(chr(int(codepoint, 16)) for codepoint in codepoints)
            if emoji in seen or any(ord(char) in SKIN_TONE_CODEPOINTS for char in emoji):
                continue
            seen.add(emoji)
            reactions.append(emoji)

    if not reactions:
        raise RuntimeError(f'No fully-qualified reactions found in {EMOJI_TEST_FILE}')
    return tuple(reactions)


ALLOWED_REACTION_LIST = _load_allowed_reactions()
ALLOWED_REACTIONS = frozenset(ALLOWED_REACTION_LIST)
ALLOWED_REACTION_VERSION = hashlib.sha256(
    '\n'.join(ALLOWED_REACTION_LIST).encode('utf-8')
).hexdigest()
EMOJI_ANNOTATIONS_DIR = os.path.join(CURRENT_DIR, 'emoji_annotations')
EMOJI_ANNOTATION_FILES = (
    ('en.json', 'annotations'),
    ('en-derived.json', 'annotationsDerived'),
    ('ru.json', 'annotations'),
    ('ru-derived.json', 'annotationsDerived'),
)


def _strip_emoji_vs16(emoji):
    return emoji.replace('\ufe0f', '')


def _annotation_words(entry):
    words = []
    if not isinstance(entry, dict):
        return words
    for key in ('tts', 'default'):
        values = entry.get(key) or []
        if isinstance(values, list):
            words.extend(str(value).strip() for value in values if str(value).strip())
    return words


def _lookup_annotation(annotation_maps, emoji):
    candidates = [emoji, _strip_emoji_vs16(emoji)]
    stripped = candidates[1]
    if stripped and '\ufe0f' not in emoji:
        candidates.append(stripped + '\ufe0f')
    for annotation_map in annotation_maps:
        for candidate in candidates:
            entry = annotation_map.get(candidate)
            if entry:
                return entry
    return None


def _normalize_search_text(text):
    return ' '.join(str(text).lower().replace('ё', 'е').split())


def _load_reaction_keywords():
    annotation_maps = []
    for filename, root_key in EMOJI_ANNOTATION_FILES:
        path = os.path.join(EMOJI_ANNOTATIONS_DIR, filename)
        if not os.path.isfile(path):
            raise FileNotFoundError(f'Emoji annotation file not found: {path}')
        with open(path, encoding='utf-8') as annotation_file:
            payload = json.load(annotation_file)
        annotation_maps.append(payload[root_key]['annotations'])

    keywords = {}
    for emoji in ALLOWED_REACTION_LIST:
        words = []
        seen = set()
        for annotation_map in annotation_maps:
            entry = _lookup_annotation([annotation_map], emoji)
            for word in _annotation_words(entry):
                normalized = _normalize_search_text(word)
                if normalized and normalized not in seen:
                    seen.add(normalized)
                    words.append(normalized)
        keywords[emoji] = ' '.join(words)
    return keywords


ALLOWED_REACTION_KEYWORDS = _load_reaction_keywords()
ALLOWED_REACTION_KEYWORDS_VERSION = hashlib.sha256(
    json.dumps(ALLOWED_REACTION_KEYWORDS, ensure_ascii=False, sort_keys=True).encode('utf-8')
).hexdigest()


def is_allowed_reaction(emoji):
    return isinstance(emoji, str) and emoji in ALLOWED_REACTIONS and not any(
        ord(char) in SKIN_TONE_CODEPOINTS for char in emoji
    )


def _can_manage_message(user, message):
    if not user or not message:
        return False
    return bool(user.get('is_admin')) or message.get('user_uuid') == user.get('uuid')


def _media_kind_from_url(media_url):
    file_ext = str(media_url or '').rsplit('.', 1)[-1].lower()
    if file_ext in ['mp4', 'webm', 'ogg', 'avi', 'mov', 'wmv', 'flv', 'mkv']:
        return 'video'
    return 'image'


def _normalize_edit_attachments(raw_attachments):
    if not isinstance(raw_attachments, list):
        return None

    attachments = []
    for attachment in raw_attachments[:10]:
        if not isinstance(attachment, dict):
            continue
        media_url = attachment.get('url')
        media_kind = attachment.get('kind') or attachment.get('type') or _media_kind_from_url(media_url)
        if media_kind not in ('image', 'video'):
            continue
        if not db.media_url_exists(media_url):
            continue
        attachments.append({
            'url': media_url,
            'kind': media_kind,
        })
    return attachments


def _serialize_message_for_clients(message):
    payload = {
        "id": message["id"],
        "type": message["type"],
        "message_type": message["type"],
        "content": message["content"],
        "datetime": message["datetime"],
        "user_uuid": message["user_uuid"],
        "username": message.get("username"),
        "edited": bool(message.get("edited")),
        "reply_to": message.get("reply_to"),
        "reply": _build_reply_info(message.get("reply_to")),
        "reactions": db.get_message_reactions(message["id"]) if message.get("id") is not None else [],
    }

    if message["type"] == "mixed":
        try:
            parsed = json.loads(message["content"])
        except (TypeError, ValueError, json.JSONDecodeError):
            parsed = {}
        payload["content"] = parsed.get("text", "") if isinstance(parsed, dict) else ""
        payload["attachments"] = parsed.get("attachments", []) if isinstance(parsed, dict) else []

    return payload


def _reply_preview_text(message):
    message_type = message.get("type")
    content = message.get("content") or ""
    text = ""
    has_attachments = message_type == "media"

    if message_type == "mixed":
        try:
            parsed = json.loads(content)
        except (TypeError, ValueError, json.JSONDecodeError):
            parsed = {}
        if isinstance(parsed, dict):
            text = parsed.get("text") or ""
            has_attachments = bool(parsed.get("attachments"))
        else:
            text = str(content)
    elif message_type != "media":
        text = str(content)

    text = str(text).replace("\n", " ").strip()
    if text:
        return text[:80]
    if has_attachments:
        return "сообщение с вложением"
    return ""


def _build_reply_info(reply_to):
    if not reply_to:
        return None
    try:
        reply_to_id = int(reply_to)
    except (TypeError, ValueError):
        return None

    original = db.get_message_by_id(reply_to_id)
    if not original:
        return {
            "id": reply_to_id,
            "username": "Unknown user",
            "content": "Deleted message",
            "deleted": True,
        }

    return {
        "id": original["id"],
        "username": original.get("username"),
        "content": _reply_preview_text(original),
        "deleted": False,
    }


def _attach_reply_info(message, reactions=None):
    payload = dict(message)
    payload["edited"] = bool(payload.get("edited"))
    payload["reply"] = _build_reply_info(payload.get("reply_to"))
    payload["reactions"] = reactions if reactions is not None else db.get_message_reactions(payload.get("id"))
    return payload


async def get_messages(request):
    """Получить последние сообщения из базы данных"""
    try:
        user_uuid = request.query.get('user', None)
        limit = int(request.query.get('limit', 20))
        raw_messages = db.get_recent_messages(limit)
        reactions_map = db.get_reactions_for_messages([message["id"] for message in raw_messages])
        messages = [
            _attach_reply_info(message, reactions_map.get(message["id"], []))
            for message in raw_messages
        ]
        return web.json_response({
            "status": "ok",
            "messages": messages,
            "total": db.get_message_count(),
            "last_read_id": db.get_last_read_id(user_uuid, initialize=True),
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def delete_chat_message(request):
    """Удалить сообщение: автор может удалить своё, админ — любое"""
    try:
        user_uuid = request.query.get('user', None)
        user = db.get_user_by_uuid(user_uuid)
        message_id_raw = request.query.get('id', None)

        if not message_id_raw:
            return web.json_response({
                "status": "error",
                "error": "Message ID is required"
            }, status=400)

        try:
            message_id = int(message_id_raw)
        except (TypeError, ValueError):
            return web.json_response({
                "status": "error",
                "error": "Invalid message ID"
            }, status=400)

        message = db.get_message_by_id(message_id)
        if not message:
            return web.json_response({
                "status": "error",
                "error": "Message not found"
            }, status=404)

        if not _can_manage_message(user, message):
            return web.json_response({
                "status": "error",
                "error": "Недостаточно прав для удаления сообщения"
            }, status=403)

        deleted = db.delete_message(message_id)
        if not deleted:
            return web.json_response({
                "status": "error",
                "error": "Message not found"
            }, status=404)

        await broadcast_to_server({
            "type": "chat_message_deleted",
            "message_id": message_id
        })

        return web.json_response({
            "status": "ok",
            "message": "Message deleted successfully",
            "message_id": message_id
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def edit_chat_message(request):
    """Изменить текст сообщения: автор может изменить своё, админ — любое"""
    try:
        user_uuid = request.query.get('user', None)
        user = db.get_user_by_uuid(user_uuid)
        message_id_raw = request.query.get('id', None)

        if not message_id_raw:
            return web.json_response({
                "status": "error",
                "error": "Message ID is required"
            }, status=400)

        try:
            message_id = int(message_id_raw)
        except (TypeError, ValueError):
            return web.json_response({
                "status": "error",
                "error": "Invalid message ID"
            }, status=400)

        try:
            data = await request.json()
        except Exception:
            data = {}

        new_text = data.get('content', '')
        if not isinstance(new_text, str):
            return web.json_response({
                "status": "error",
                "error": "Content must be a string"
            }, status=400)
        new_text = new_text.strip()

        message = db.get_message_by_id(message_id)
        if not message:
            return web.json_response({
                "status": "error",
                "error": "Message not found"
            }, status=404)

        if not _can_manage_message(user, message):
            return web.json_response({
                "status": "error",
                "error": "Недостаточно прав для изменения сообщения"
            }, status=403)

        if message['type'] not in ('text', 'mixed', 'media'):
            return web.json_response({
                "status": "error",
                "error": "Unsupported message type"
            }, status=400)

        old_paths = db.get_message_media_paths(message)
        if 'attachments' in data:
            attachments = _normalize_edit_attachments(data.get('attachments'))
            if attachments is None:
                return web.json_response({
                    "status": "error",
                    "error": "Attachments must be a list"
                }, status=400)
        elif message['type'] == 'mixed':
            try:
                parsed = json.loads(message['content'])
            except (TypeError, ValueError, json.JSONDecodeError):
                parsed = {"text": "", "attachments": []}
            attachments = parsed.get('attachments', []) if isinstance(parsed, dict) else []
        elif message['type'] == 'media':
            attachments = [{
                "url": message['content'],
                "kind": _media_kind_from_url(message['content'])
            }]
        else:
            attachments = []

        if not new_text and not attachments:
            return web.json_response({
                "status": "error",
                "error": "Текст сообщения не может быть пустым"
            }, status=400)

        if attachments:
            updated = db.update_message(
                message_id,
                'mixed',
                json.dumps({"text": new_text, "attachments": attachments}, ensure_ascii=False)
            )
        else:
            updated = db.update_message(message_id, 'text', new_text)

        if not updated:
            return web.json_response({
                "status": "error",
                "error": "Message not found"
            }, status=404)

        new_paths = {attachment.get('url') for attachment in attachments if isinstance(attachment, dict)}
        for old_path in old_paths:
            if old_path not in new_paths and not db.is_media_url_referenced(old_path):
                db._delete_media_file(old_path)

        client_message = _serialize_message_for_clients(updated)
        await broadcast_to_server({
            "type": "chat_message_edited",
            **client_message
        })

        return web.json_response({
            "status": "ok",
            "message": client_message
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def get_reaction_emojis(request):
    """Список стандартных реакций без оттенков кожи"""
    return web.json_response({
        "status": "ok",
        "version": ALLOWED_REACTION_VERSION,
        "emojis": list(ALLOWED_REACTION_LIST),
    })


async def get_reaction_keywords(request):
    """Словарь слов для локального поиска реакций"""
    return web.json_response({
        "status": "ok",
        "version": ALLOWED_REACTION_KEYWORDS_VERSION,
        "keywords": ALLOWED_REACTION_KEYWORDS,
    })


EMOJI_IMAGE_CACHE_DIR = os.path.join(CURRENT_DIR, 'emoji_cache')


def _emoji_code_candidates(emoji):
    codepoints = [ord(char) for char in emoji]
    variants = []
    for drop_vs16 in (True, False):
        filtered = [cp for cp in codepoints if not (drop_vs16 and cp == 0xFE0F)]
        if not filtered:
            continue
        variants.append('_'.join(f'{cp:x}' for cp in filtered))
        variants.append('_'.join(f'{cp:04x}' for cp in filtered))
    seen = set()
    result = []
    for item in variants:
        if item not in seen:
            seen.add(item)
            result.append(item)
    return result


async def _download_noto_emoji_png(emoji):
    timeout = aiohttp.ClientTimeout(total=15)
    async with aiohttp.ClientSession(timeout=timeout) as session:
        for codes in _emoji_code_candidates(emoji):
            url = f'https://fonts.gstatic.com/s/e/notoemoji/latest/{codes}/128.png'
            try:
                async with session.get(url) as response:
                    if response.status == 200:
                        data = await response.read()
                        if data:
                            return data
            except Exception:
                continue
    return None


async def get_emoji_image(request):
    """PNG эмодзи для клиентов, у которых нет системного глифа"""
    emoji = request.query.get('emoji', '')
    if not is_allowed_reaction(emoji):
        raise web.HTTPNotFound()

    os.makedirs(EMOJI_IMAGE_CACHE_DIR, exist_ok=True)
    cache_key = '_'.join(f'{ord(char):x}' for char in emoji)
    cache_path = os.path.join(EMOJI_IMAGE_CACHE_DIR, f'{cache_key}.png')
    headers = {'Cache-Control': 'public, max-age=604800'}
    if os.path.isfile(cache_path) and os.path.getsize(cache_path) > 0:
        return web.FileResponse(cache_path, headers=headers)

    data = await _download_noto_emoji_png(emoji)
    if not data:
        raise web.HTTPNotFound()
    with open(cache_path, 'wb') as cache_file:
        cache_file.write(data)
    return web.Response(body=data, content_type='image/png', headers=headers)


async def toggle_message_reaction(request):
    """Поставить или снять реакцию на сообщение"""
    try:
        user_uuid = request.query.get('user', None)
        user = db.get_user_by_uuid(user_uuid)
        message_id_raw = request.query.get('id', None)

        if not user:
            return web.json_response({
                "status": "error",
                "error": "User not found"
            }, status=404)

        if not message_id_raw:
            return web.json_response({
                "status": "error",
                "error": "Message id is required"
            }, status=400)

        try:
            message_id = int(message_id_raw)
        except (TypeError, ValueError):
            return web.json_response({
                "status": "error",
                "error": "Invalid message id"
            }, status=400)

        message = db.get_message_by_id(message_id)
        if not message:
            return web.json_response({
                "status": "error",
                "error": "Message not found"
            }, status=404)

        try:
            data = await request.json()
        except Exception:
            data = {}

        emoji = data.get('emoji') if isinstance(data, dict) else None
        if not is_allowed_reaction(emoji):
            return web.json_response({
                "status": "error",
                "error": "Unsupported reaction"
            }, status=400)

        try:
            reactions = db.toggle_message_reaction(message_id, user_uuid, emoji)
        except ValueError as error:
            if str(error) == 'reaction_limit':
                return web.json_response({
                    "status": "error",
                    "error": f"Можно поставить не больше {MAX_REACTIONS_PER_USER_PER_MESSAGE} реакций на одно сообщение"
                }, status=400)
            raise
        payload = {
            "type": "chat_message_reaction",
            "message_id": message_id,
            "reactions": reactions,
        }
        await broadcast_to_server(payload)
        return web.json_response({
            "status": "ok",
            "message_id": message_id,
            "reactions": reactions,
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def get_current_user(request):
    """Получить информацию о текущем пользователе по UUID"""
    try:
        user_uuid = request.query.get('user', None)
        user = db.get_user_by_uuid(user_uuid)

        if not user:
            return web.HTTPNotFound()

        return web.json_response({
            "status": "ok",
            "user": user
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def get_voice_rooms(request):
    """Получить список всех голосовых комнат"""
    try:
        rooms = db.get_voice_rooms()
        return web.json_response({
            "status": "ok",
            "rooms": rooms
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def upload_media(request):
    """Загрузка медиа файлов (изображений/видео)"""
    try:
        user_uuid = request.query.get('user', None)
        user = db.get_user_by_uuid(user_uuid)
        # Читаем multipart данные
        reader = await request.multipart()
        field = await reader.next()

        if not field or field.name != 'file':
            return web.json_response({
                "status": "error",
                "error": "No file provided"
            }, status=400)

        # Проверяем тип файла
        filename = field.filename
        if not filename:
            content_type = (field.headers.get('Content-Type') or '').lower()
            if content_type.startswith('image/'):
                extension = content_type.split('/', 1)[-1].split(';')[0] or 'png'
                filename = f'paste.{extension}'
            elif content_type.startswith('video/'):
                extension = content_type.split('/', 1)[-1].split(';')[0] or 'mp4'
                filename = f'paste.{extension}'
            else:
                return web.json_response({
                    "status": "error",
                    "error": "No filename provided"
                }, status=400)

        # Определяем тип медиа
        file_ext = filename.lower().split('.')[-1]
        is_image = file_ext in ['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'svg']
        is_video = file_ext in ['mp4', 'webm', 'ogg', 'avi', 'mov', 'wmv', 'flv', 'mkv']

        if not (is_image or is_video):
            return web.json_response({
                "status": "error",
                "error": "Unsupported file type"
            }, status=400)

        # Создаем уникальное имя файла
        import uuid as uuid_lib
        unique_id = uuid_lib.uuid4().hex
        new_filename = f"{unique_id}_{filename}"
        media_path = f"./static/media/{new_filename}"

        # Сохраняем файл
        size = 0
        with open(media_path, 'wb') as f:
            while True:
                chunk = await field.read_chunk()
                if not chunk:
                    break
                size += len(chunk)
                f.write(chunk)

        # Проверяем размер файла (макс 50MB)
        if size > MAX_UPLOAD_SIZE:
            os.remove(media_path)
            return web.json_response({
                "status": "error",
                "error": "File too large (max 50MB)"
            }, status=400)

        # Сохраняем информацию о файле в БД
        media_type = 'image' if is_image else 'video'
        media_url = f"/static/media/{new_filename}"
        attach_only = request.query.get('attach', '').lower() in ('1', 'true', 'yes')
        message_id = None
        if not attach_only:
            message_id = db.add_message('media', media_url, user_uuid)

        return web.json_response({
            "status": "ok",
            "message": "File uploaded successfully",
            "file": {
                "id": message_id,
                "filename": new_filename,
                "original_name": filename,
                "url": media_url,
                "type": media_type,
                "size": size,
                "user_uuid": user_uuid,
                "username": user['username'] if user else None,
                "datetime": datetime.now().isoformat()
            }
        })

    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def upload_avatar(request):
    """Загрузка аватарки пользователя"""
    try:
        user_uuid = request.query.get('user', None)

        # Читаем multipart данные
        reader = await request.multipart()
        field = await reader.next()

        if not field or field.name != 'file':
            return web.json_response({
                "status": "error",
                "error": "No file provided"
            }, status=400)

        # Проверяем тип файла
        filename = field.filename
        if not filename:
            return web.json_response({
                "status": "error",
                "error": "No filename provided"
            }, status=400)

        # Определяем тип файла (только изображения)
        file_ext = filename.lower().split('.')[-1]
        allowed_extensions = ['jpg', 'jpeg', 'png']

        if file_ext not in allowed_extensions:
            return web.json_response({
                "status": "error",
                "error": "Unsupported file type. Only images are allowed."
            }, status=400)

        new_filename = f"{user_uuid}_avatar.jpg"
        avatar_path = f"./static/avatars/{new_filename}"

        # Сохраняем файл
        avatar_buffer = io.BytesIO()
        while True:
            chunk = await field.read_chunk()
            if not chunk:
                break
            avatar_buffer.write(chunk)
        avatar_buffer.seek(0)

        # Проверяем размер файла (макс 10MB)
        if avatar_buffer.getbuffer().nbytes > 10 * 1024 * 1024:
            os.remove(avatar_path)
            return web.json_response({
                "status": "error",
                "error": "File too large (max 10MB)"
            }, status=400)

        image = Image.open(avatar_buffer)
        if file_ext == 'png':
            image = image.convert('RGB')
        image = image.resize((256, 256), Image.Resampling.LANCZOS)
        image.save(avatar_path)

        # Обновляем аватарку пользователя в БД
        avatar_url = f"/static/avatars/{new_filename}"
        db.update_user_avatar(user_uuid, avatar_url)

        return web.json_response({
            "status": "ok",
            "message": "Avatar uploaded successfully",
            "avatar": {
                "url": avatar_url,
                "filename": new_filename,
                "original_name": filename
            }
        })

    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def mark_messages_read(request):
    try:
        user_uuid = request.query.get('user', None)
        data = await request.json()
        try:
            last_read_id = int(data.get('last_read_id') or 0)
        except (TypeError, ValueError):
            return web.json_response({
                "status": "error",
                "error": "Invalid last_read_id"
            }, status=400)
        if last_read_id <= 0:
            return web.json_response({
                "status": "error",
                "error": "last_read_id is required"
            }, status=400)
        next_id = await apply_chat_read(user_uuid, last_read_id)
        return web.json_response({
            "status": "ok",
            "last_read_id": next_id,
        })
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def register_push_token(request):
    try:
        user_uuid = request.query.get('user', None)
        data = await request.json()
        token = str(data.get('token', '')).strip()
        if not token:
            return web.json_response({
                "status": "error",
                "error": "Token is required"
            }, status=400)
        db.save_push_token(user_uuid, token)
        return web.json_response({"status": "ok"})
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def unregister_push_token(request):
    try:
        user_uuid = request.query.get('user', None)
        data = await request.json()
        token = str(data.get('token', '')).strip()
        if not token:
            return web.json_response({
                "status": "error",
                "error": "Token is required"
            }, status=400)
        db.delete_push_token(token, user_uuid)
        return web.json_response({"status": "ok"})
    except Exception as e:
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)


async def get_turn_creds(request):
    """Получить TURN credentials для пользователя"""
    try:
        user_uuid = request.query.get('user', None)
        if not user_uuid:
            return web.json_response({
                "status": "error",
                "error": "User UUID is required"
            }, status=400)

        if not TURN_SECRET_KEY:
            raise ValueError("TURN Secret key is not set! Check your environment variables.")

        timestamp = int(time.time()) + 86400  # 24 hours
        username = f"{timestamp}:{user_uuid}"

        # HMAC-SHA1
        digester = hmac.new(TURN_SECRET_KEY.encode('utf-8'), username.encode('utf-8'), hashlib.sha1)
        password = base64.b64encode(digester.digest()).decode('utf-8')

        return web.json_response({
            "turn_username": username,
            "turn_password": password
        })
    except Exception as e:
        print(f"❌ Error generating TURN credentials: {e}")
        return web.json_response({
            "status": "error",
            "error": str(e)
        }, status=500)
