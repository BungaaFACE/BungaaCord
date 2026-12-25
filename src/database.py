# database.py
import json
import sqlite3
import os
from datetime import datetime, timezone
from typing import Optional, List, Dict, Any
from loguru import logger

from config import MAX_CHAT_MESSAGES, CURRENT_DIR, MAX_REACTIONS_PER_USER_PER_MESSAGE


class Database:
    def __init__(self, db_path: str = "app.db", max_messages=20):
        self.db_path = db_path
        self.conn: Optional[sqlite3.Connection] = None
        self.MAX_MESSAGES = max_messages

    def connect(self):
        """Установить соединение с базой данных"""
        self.conn = sqlite3.connect(self.db_path, check_same_thread=False)
        self.conn.row_factory = sqlite3.Row

    def close(self):
        """Закрыть соединение с базой данных"""
        if self.conn:
            self.conn.close()

    def init_tables(self):
        """Инициализировать таблицы в базе данных"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Создание таблицы Users
        cursor.execute('''
            CREATE TABLE IF NOT EXISTS Users (
                uuid TEXT PRIMARY KEY,
                username TEXT UNIQUE NOT NULL,
                is_admin BOOLEAN NOT NULL DEFAULT FALSE,
                avatar TEXT DEFAULT NULL
            )
        ''')

        # Создание таблицы Messages
        cursor.execute('''
            CREATE TABLE IF NOT EXISTS Messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                type TEXT NOT NULL,
                content TEXT NOT NULL,
                datetime TEXT NOT NULL,
                user_uuid TEXT,
                edited INTEGER NOT NULL DEFAULT 0,
                reply_to INTEGER,
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')

        # Создание таблицы VoiceRooms
        cursor.execute('''
            CREATE TABLE IF NOT EXISTS VoiceRooms (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT UNIQUE NOT NULL
            )
        ''')

        cursor.execute('''
            CREATE TABLE IF NOT EXISTS MessageReactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                message_id INTEGER NOT NULL,
                user_uuid TEXT NOT NULL,
                emoji TEXT NOT NULL,
                UNIQUE(message_id, user_uuid, emoji),
                FOREIGN KEY (message_id) REFERENCES Messages (id),
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')

        cursor.execute('''
            CREATE TABLE IF NOT EXISTS PushTokens (
                token TEXT PRIMARY KEY,
                user_uuid TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')

        cursor.execute('''
            CREATE TABLE IF NOT EXISTS ChatReads (
                user_uuid TEXT PRIMARY KEY,
                last_read_id INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')

        self.conn.commit()

        # Выполняем миграцию базы данных
        self.migrate_database()

    def add_admin_user(self, uuid: str, username: str):
        """Добавить администратора в таблицу Users"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Проверяем, существует ли уже пользователь
        cursor.execute('SELECT * FROM Users WHERE uuid = ?', (uuid,))
        existing_user = cursor.fetchone()

        if not existing_user:
            # Добавляем администратора
            cursor.execute(
                'INSERT INTO Users (uuid, username, is_admin) VALUES (?, ?, ?)',
                (uuid, username, True)
            )
            self.conn.commit()
            logger.info(f"Администратор {username} добавлен в базу данных")
        else:
            logger.info(f"Администратор {username} уже существует в базе данных")

    def add_user(self, uuid: str, username: str, is_admin: bool = False):
        """Добавить обычного пользователя в таблицу Users"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Проверяем, существует ли уже пользователь
        cursor.execute('SELECT * FROM Users WHERE uuid = ?', (uuid,))
        existing_user = cursor.fetchone()

        if not existing_user:
            # Добавляем пользователя
            cursor.execute(
                'INSERT INTO Users (uuid, username, is_admin) VALUES (?, ?, ?)',
                (uuid, username, is_admin)
            )
            self.conn.commit()
            logger.info(f"Пользователь {username} добавлен в базу данных")
            return True
        else:
            logger.info(f"Пользователь {username} уже существует в базе данных")
            return False

    def add_message(self, message_type: str, content: str, user_uuid: Optional[str] = None, reply_to: Optional[int] = None) -> int:
        """Добавить сообщение в таблицу Messages"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Добавляем новое сообщение
        datetime_str = datetime.now(timezone.utc).isoformat()
        cursor.execute(
            'INSERT INTO Messages (type, content, datetime, user_uuid, reply_to) VALUES (?, ?, ?, ?, ?)',
            (message_type, content, datetime_str, user_uuid, reply_to)
        )

        message_id = cursor.lastrowid
        self.conn.commit()

        # Проверяем лимит сообщений и удаляем старые при необходимости
        self._enforce_message_limit(message_type)

        return message_id

    def _enforce_message_limit(self, message_type: str):
        """Проверить и применить ограничение на количество сообщений"""
        if not self.conn:
            return

        cursor = self.conn.cursor()

        # Получаем общее количество сообщений
        cursor.execute('SELECT COUNT(*) as count FROM Messages')
        count = cursor.fetchone()['count']

        # Если превышен лимит, удаляем самые старые сообщения
        if count > self.MAX_MESSAGES:
            # Получаем ID самых старых сообщений, которые нужно удалить
            cursor.execute('''
                SELECT id, type, content FROM Messages 
                ORDER BY datetime ASC 
                LIMIT ?
            ''', (count - self.MAX_MESSAGES,))

            messages_to_delete = cursor.fetchall()

            for message in messages_to_delete:
                self._delete_message_media_files(message)

                cursor.execute('DELETE FROM MessageReactions WHERE message_id = ?', (message['id'],))
                # Удаляем запись из базы данных
                cursor.execute('DELETE FROM Messages WHERE id = ?', (message['id'],))

            self.conn.commit()
            logger.info(f"Удалено {len(messages_to_delete)} старых сообщений для соблюдения лимита")

    def _delete_media_file(self, file_path: str):
        """Удалить медиа файл с диска"""
        try:
            # Преобразуем относительный путь в абсолютный
            if file_path.startswith('/static/media/'):
                file_path = '.' + file_path
            else:
                # Добавляем путь к папке static/media
                file_path = f'./static/media/{file_path}'

            if os.path.exists(file_path):
                os.remove(file_path)
                logger.info(f"Медиа файл удален: {file_path}")
        except Exception as e:
            logger.info(f"Ошибка при удалении медиа файла {file_path}: {e}")

    def get_message_media_paths(self, message: Dict[str, Any]) -> List[str]:
        """Получить пути медиафайлов, связанных с сообщением"""
        if not isinstance(message, dict):
            message = dict(message)
        message_type = message.get('type')
        content = message.get('content') or ''

        if message_type == 'media':
            return [content] if content else []

        if message_type != 'mixed':
            return []

        try:
            payload = json.loads(content)
        except (TypeError, ValueError, json.JSONDecodeError):
            return []

        attachments = payload.get('attachments') if isinstance(payload, dict) else None
        if not isinstance(attachments, list):
            return []

        paths = []
        for attachment in attachments:
            if isinstance(attachment, dict):
                url = attachment.get('url')
            else:
                url = attachment
            if isinstance(url, str) and url:
                paths.append(url)
        return paths

    def _delete_message_media_files(self, message: Dict[str, Any]):
        """Удалить все медиафайлы сообщения"""
        for file_path in self.get_message_media_paths(message):
            self._delete_media_file(file_path)

    def media_url_exists(self, media_url: str) -> bool:
        """Проверить, что URL указывает на существующий файл в static/media"""
        if not isinstance(media_url, str):
            return False
        if not media_url.startswith('/static/media/') or '..' in media_url:
            return False

        file_path = '.' + media_url
        return os.path.isfile(file_path)

    def is_media_url_referenced(self, media_url: str) -> bool:
        """Проверить, используется ли медиафайл хотя бы в одном сообщении"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute("SELECT id, type, content FROM Messages WHERE type IN ('media', 'mixed')")
        for row in cursor.fetchall():
            if media_url in self.get_message_media_paths(dict(row)):
                return True
        return False

    def get_user_by_uuid(self, uuid: str) -> Optional[Dict[str, Any]]:
        """Получить пользователя по UUID"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('SELECT * FROM Users WHERE uuid = ?', (uuid,))
        row = cursor.fetchone()

        if row:
            return dict(row)
        return None

    def get_user_by_username(self, username: str) -> Optional[Dict[str, Any]]:
        """Получить пользователя по имени"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('SELECT * FROM Users WHERE username = ?', (username,))
        row = cursor.fetchone()

        if row:
            return dict(row)
        return None

    def get_recent_messages(self, limit: int = 20) -> List[Dict[str, Any]]:
        """Получить последние сообщения"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('''
            SELECT M.*, U.username 
            FROM Messages M 
            LEFT JOIN Users U ON M.user_uuid = U.uuid
            ORDER BY M.datetime DESC 
            LIMIT ?
        ''', (limit,))

        rows = cursor.fetchall()
        return [dict(row) for row in rows]

    def get_message_count(self) -> int:
        """Получить общее количество сообщений"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('SELECT COUNT(*) as count FROM Messages')
        return cursor.fetchone()['count']

    def get_message_by_id(self, message_id: int) -> Optional[Dict[str, Any]]:
        """Получить сообщение по ID"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('''
            SELECT M.*, U.username
            FROM Messages M
            LEFT JOIN Users U ON M.user_uuid = U.uuid
            WHERE M.id = ?
        ''', (message_id,))
        row = cursor.fetchone()

        if row:
            return dict(row)
        return None

    def get_latest_media_message(self, content: str, user_uuid: str) -> Optional[Dict[str, Any]]:
        """Получить последнее медиа-сообщение пользователя по URL файла"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('''
            SELECT M.*, U.username
            FROM Messages M
            LEFT JOIN Users U ON M.user_uuid = U.uuid
            WHERE M.type = 'media' AND M.content = ? AND M.user_uuid = ?
            ORDER BY M.id DESC
            LIMIT 1
        ''', (content, user_uuid))
        row = cursor.fetchone()

        if row:
            return dict(row)
        return None

    def delete_message(self, message_id: int) -> Optional[Dict[str, Any]]:
        """Удалить сообщение по ID. Для медиа также удаляет файл с диска"""
        if not self.conn:
            self.connect()

        message = self.get_message_by_id(message_id)
        if not message:
            return None

        self._delete_message_media_files(message)

        cursor = self.conn.cursor()
        cursor.execute('DELETE FROM MessageReactions WHERE message_id = ?', (message_id,))
        cursor.execute('DELETE FROM Messages WHERE id = ?', (message_id,))
        self.conn.commit()

        logger.info(f"Сообщение {message_id} удалено из базы данных")
        return message

    def update_message(self, message_id: int, message_type: str, content: str) -> Optional[Dict[str, Any]]:
        """Обновить тип и содержимое сообщения"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute(
            'UPDATE Messages SET type = ?, content = ?, edited = 1 WHERE id = ?',
            (message_type, content, message_id)
        )
        self.conn.commit()

        if cursor.rowcount == 0:
            return None

        logger.info(f"Сообщение {message_id} обновлено в базе данных")
        return self.get_message_by_id(message_id)

    def delete_user(self, uuid: str) -> bool:
        """Удалить пользователя по UUID"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Проверяем, существует ли пользователь
        cursor.execute('SELECT * FROM Users WHERE uuid = ?', (uuid,))
        user = cursor.fetchone()

        if not user:
            return False

        # Удаляем пользователя
        cursor.execute('DELETE FROM Users WHERE uuid = ?', (uuid,))
        self.conn.commit()

        logger.info(f"Пользователь {user['username']} удален из базы данных")
        return True

    def add_voice_room(self, room_name: str) -> bool:
        """Добавить голосовую комнату"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        try:
            cursor.execute('INSERT INTO VoiceRooms (name) VALUES (?)', (room_name,))
            self.conn.commit()
            logger.info(f"Комната '{room_name}' добавлена в базу данных")
            return True
        except sqlite3.IntegrityError:
            logger.info(f"Комната '{room_name}' уже существует")
            return False

    def get_voice_rooms(self) -> List[Dict[str, Any]]:
        """Получить список всех голосовых комнат"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('SELECT id, name FROM VoiceRooms ORDER BY name')
        rows = cursor.fetchall()
        return [dict(row) for row in rows]

    def get_voice_room_by_name(self, room_name: str) -> Optional[Dict[str, Any]]:
        """Получить комнату по имени"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('SELECT id, name FROM VoiceRooms WHERE name = ?', (room_name,))
        row = cursor.fetchone()

        if row:
            return dict(row)
        return None

    def voice_room_exists(self, room_name: str) -> bool:
        """Проверить, существует ли комната"""
        return self.get_voice_room_by_name(room_name) is not None

    def init_default_rooms(self):
        """Инициализировать комнаты по умолчанию"""
        if not self.conn:
            self.connect()

        # Добавляем комнату General, если ее нет
        if not self.voice_room_exists('General'):
            self.add_voice_room('General')
            logger.info("Комната 'General' добавлена по умолчанию")
        else:
            logger.info("Комната 'General' уже существует")

    def migrate_database(self):
        """Миграция базы данных для добавления столбца edited"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute('PRAGMA table_info(Messages)')
        columns = [row['name'] for row in cursor.fetchall()]
        if 'edited' not in columns:
            cursor.execute('ALTER TABLE Messages ADD COLUMN edited INTEGER NOT NULL DEFAULT 0')
            self.conn.commit()
            logger.info("В таблицу Messages добавлен столбец edited")
        if 'reply_to' not in columns:
            cursor.execute('ALTER TABLE Messages ADD COLUMN reply_to INTEGER')
            self.conn.commit()
            logger.info("В таблицу Messages добавлен столбец reply_to")

        cursor.execute('''
            CREATE TABLE IF NOT EXISTS MessageReactions (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                message_id INTEGER NOT NULL,
                user_uuid TEXT NOT NULL,
                emoji TEXT NOT NULL,
                UNIQUE(message_id, user_uuid, emoji),
                FOREIGN KEY (message_id) REFERENCES Messages (id),
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')
        cursor.execute('''
            CREATE TABLE IF NOT EXISTS PushTokens (
                token TEXT PRIMARY KEY,
                user_uuid TEXT NOT NULL,
                updated_at TEXT NOT NULL,
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')
        cursor.execute('''
            CREATE TABLE IF NOT EXISTS ChatReads (
                user_uuid TEXT PRIMARY KEY,
                last_read_id INTEGER NOT NULL DEFAULT 0,
                FOREIGN KEY (user_uuid) REFERENCES Users (uuid)
            )
        ''')
        self.conn.commit()

    def save_push_token(self, user_uuid: str, token: str) -> None:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute(
            '''
            INSERT INTO PushTokens (token, user_uuid, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(token) DO UPDATE SET
                user_uuid = excluded.user_uuid,
                updated_at = excluded.updated_at
            ''',
            (token, user_uuid, datetime.now(timezone.utc).isoformat()),
        )
        self.conn.commit()

    def delete_push_token(self, token: str, user_uuid: str | None = None) -> None:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        if user_uuid:
            cursor.execute(
                'DELETE FROM PushTokens WHERE token = ? AND user_uuid = ?',
                (token, user_uuid),
            )
        else:
            cursor.execute('DELETE FROM PushTokens WHERE token = ?', (token,))
        self.conn.commit()

    def delete_push_tokens(self, tokens: List[str]) -> None:
        if not tokens:
            return
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.executemany('DELETE FROM PushTokens WHERE token = ?', [(token,) for token in tokens])
        self.conn.commit()

    def get_push_tokens(self, exclude_uuid: str | None = None) -> List[str]:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        if exclude_uuid:
            cursor.execute(
                'SELECT token FROM PushTokens WHERE user_uuid != ?',
                (exclude_uuid,),
            )
        else:
            cursor.execute('SELECT token FROM PushTokens')
        return [row['token'] for row in cursor.fetchall()]

    def get_push_token_rows(self) -> List[Dict[str, Any]]:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute('SELECT token, user_uuid FROM PushTokens')
        return [dict(row) for row in cursor.fetchall()]

    def get_push_tokens_for_user(self, user_uuid: str) -> List[str]:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute('SELECT token FROM PushTokens WHERE user_uuid = ?', (user_uuid,))
        return [row['token'] for row in cursor.fetchall()]

    def get_max_message_id(self) -> int:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute('SELECT MAX(id) AS max_id FROM Messages')
        row = cursor.fetchone()
        return int(row['max_id'] or 0)

    def get_last_read_id(self, user_uuid: str, initialize: bool = False) -> int:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute('SELECT last_read_id FROM ChatReads WHERE user_uuid = ?', (user_uuid,))
        row = cursor.fetchone()
        if row:
            return int(row['last_read_id'] or 0)
        if not initialize:
            return 0
        max_id = self.get_max_message_id()
        cursor.execute(
            'INSERT INTO ChatReads (user_uuid, last_read_id) VALUES (?, ?)',
            (user_uuid, max_id),
        )
        self.conn.commit()
        return max_id

    def set_last_read_id(self, user_uuid: str, last_read_id: int) -> int:
        if not self.conn:
            self.connect()
        current = self.get_last_read_id(user_uuid, initialize=False)
        next_id = max(current, int(last_read_id or 0))
        if next_id == current and self._chat_read_exists(user_uuid):
            return current
        cursor = self.conn.cursor()
        cursor.execute(
            '''
            INSERT INTO ChatReads (user_uuid, last_read_id)
            VALUES (?, ?)
            ON CONFLICT(user_uuid) DO UPDATE SET
                last_read_id = excluded.last_read_id
            ''',
            (user_uuid, next_id),
        )
        self.conn.commit()
        return next_id

    def _chat_read_exists(self, user_uuid: str) -> bool:
        if not self.conn:
            self.connect()
        cursor = self.conn.cursor()
        cursor.execute('SELECT 1 FROM ChatReads WHERE user_uuid = ?', (user_uuid,))
        return cursor.fetchone() is not None

    def _group_reaction_rows(self, rows) -> Dict[int, List[Dict[str, Any]]]:
        grouped: Dict[int, Dict[str, Dict[str, Any]]] = {}
        for row in rows:
            message_id = row['message_id']
            emoji = row['emoji']
            grouped.setdefault(message_id, {})
            if emoji not in grouped[message_id]:
                grouped[message_id][emoji] = {
                    'emoji': emoji,
                    'count': 0,
                    'users': [],
                }
            grouped[message_id][emoji]['count'] += 1
            grouped[message_id][emoji]['users'].append({
                'uuid': row['user_uuid'],
                'username': row['username'] or 'Unknown',
            })

        return {
            message_id: list(emojis.values())
            for message_id, emojis in grouped.items()
        }

    def get_reactions_for_messages(self, message_ids: List[int]) -> Dict[int, List[Dict[str, Any]]]:
        if not self.conn:
            self.connect()
        if not message_ids:
            return {}

        placeholders = ','.join('?' for _ in message_ids)
        cursor = self.conn.cursor()
        cursor.execute(f'''
            SELECT R.message_id, R.emoji, R.user_uuid, U.username
            FROM MessageReactions R
            LEFT JOIN Users U ON U.uuid = R.user_uuid
            WHERE R.message_id IN ({placeholders})
            ORDER BY R.id ASC
        ''', tuple(message_ids))
        return self._group_reaction_rows(cursor.fetchall())

    def get_message_reactions(self, message_id: int) -> List[Dict[str, Any]]:
        return self.get_reactions_for_messages([message_id]).get(message_id, [])

    def toggle_message_reaction(self, message_id: int, user_uuid: str, emoji: str) -> List[Dict[str, Any]]:
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()
        cursor.execute(
            '''
            SELECT id FROM MessageReactions
            WHERE message_id = ? AND user_uuid = ? AND emoji = ?
            ''',
            (message_id, user_uuid, emoji)
        )
        existing = cursor.fetchone()
        if existing:
            cursor.execute('DELETE FROM MessageReactions WHERE id = ?', (existing['id'],))
        else:
            cursor.execute(
                '''
                SELECT COUNT(*) AS reaction_count
                FROM MessageReactions
                WHERE message_id = ? AND user_uuid = ?
                ''',
                (message_id, user_uuid)
            )
            reaction_count = cursor.fetchone()['reaction_count']
            if reaction_count >= MAX_REACTIONS_PER_USER_PER_MESSAGE:
                raise ValueError('reaction_limit')
            cursor.execute(
                '''
                INSERT INTO MessageReactions (message_id, user_uuid, emoji)
                VALUES (?, ?, ?)
                ''',
                (message_id, user_uuid, emoji)
            )
        self.conn.commit()
        return self.get_message_reactions(message_id)

    def update_user_avatar(self, uuid: str, avatar_path: str) -> bool:
        """Обновить аватарку пользователя"""
        if not self.conn:
            self.connect()

        cursor = self.conn.cursor()

        # Получаем текущий путь к аватарке, если он есть
        cursor.execute('SELECT avatar FROM Users WHERE uuid = ?', (uuid,))
        result = cursor.fetchone()
        old_avatar_path = result['avatar'] if result else None

        # Обновляем аватарку
        cursor.execute(
            'UPDATE Users SET avatar = ? WHERE uuid = ?',
            (avatar_path, uuid)
        )
        self.conn.commit()

        # Если у пользователя была старая аватарка, удаляем её
        if old_avatar_path and old_avatar_path != avatar_path:
            self._delete_avatar_file(old_avatar_path)

        logger.info(f"Аватарка пользователя обновлена: {avatar_path}")
        return True


db = Database(max_messages=MAX_CHAT_MESSAGES, db_path=os.path.join(CURRENT_DIR, "db", "app.db"))
