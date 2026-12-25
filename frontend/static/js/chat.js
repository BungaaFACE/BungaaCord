// chat.js - Логика чата с поддержкой медиа файлов

const chatDateFormatter = new Intl.DateTimeFormat('ru-RU', {
    day: 'numeric',
    month: 'long',
    hour: '2-digit',
    minute: '2-digit',
    hour12: false
});

const CHAT_URL_PATTERN = /(?:https?:\/\/|www\.)[^\s<>"']+|(?:[a-zA-Z0-9-]+\.)+(?:com|org|net|edu|gov|ru|io|dev|app|me|co|info|gg|tv|ai|xyz|uk|de|fr|pro|online|site|club|live)(?::\d+)?(?:\/[^\s<>"']*)?/gi;

function trimChatUrlMatch(rawUrl) {
    return rawUrl.replace(/[),.!?;:]+$/g, '');
}

function toAbsoluteChatUrl(rawUrl) {
    if (/^https?:\/\//i.test(rawUrl)) {
        return rawUrl;
    }
    return `https://${rawUrl}`;
}

function getChatUrlDomain(absoluteUrl) {
    try {
        return new URL(absoluteUrl).hostname.replace(/^www\./i, '');
    } catch (error) {
        return absoluteUrl;
    }
}

class ChatManager {
    constructor() {
        this.chatMessages = document.getElementById('chatMessages');
        this.chatScrollBottomBtn = document.getElementById('chatScrollBottomBtn');
        this.chatScrollBottomUnread = document.getElementById('chatScrollBottomUnread');
        this.chatReactionPicker = document.getElementById('chatReactionPicker');
        this.chatInput = document.getElementById('chatInput');
        this.sendMessageBtn = document.getElementById('sendMessageBtn');
        this.attachFileBtn = document.getElementById('attachFileBtn');
        this.fileInput = document.getElementById('fileInput');
        this.chatContainer = document.getElementById('chatContainer');
        this.chatAttachments = document.getElementById('chatAttachments');
        this.chatEditBanner = document.getElementById('chatEditBanner');
        this.chatEditBannerPreview = document.getElementById('chatEditBannerPreview');
        this.chatEditCancelBtn = document.getElementById('chatEditCancelBtn');
        this.chatReplyBanner = document.getElementById('chatReplyBanner');
        this.chatReplyBannerPreview = document.getElementById('chatReplyBannerPreview');
        this.chatReplyCancelBtn = document.getElementById('chatReplyCancelBtn');
        this.dragOverlay = document.getElementById('dragOverlay');
        this.modal = document.getElementById('imageModal');
        this.modalImage = document.getElementById('modalImage');
        this.imageModalStage = document.getElementById('imageModalStage');
        this.imageModalToolbar = document.getElementById('imageModalToolbar');
        this.modalCopyBtn = document.getElementById('modalCopyBtn');
        this.modalZoomInBtn = document.getElementById('modalZoomInBtn');
        this.modalZoomOutBtn = document.getElementById('modalZoomOutBtn');
        this.closeModal = document.getElementById('modalCloseBtn');
        this.modalScale = 1;
        this.modalPanX = 0;
        this.modalPanY = 0;
        this.modalDragging = false;
        this.modalDidPan = false;
        this.modalDragStartX = 0;
        this.modalDragStartY = 0;
        this.modalPanStartX = 0;
        this.modalPanStartY = 0;
        this.modalMinScale = 0.5;
        this.modalMaxScale = 7;
        this.modalScaleStep = 0.25;
        
        this.currentUserUUID = window.currentUserUUID || '';
        this.currentUsername = window.currentUsername || '';
        this.ws = null; // Будет установлено после подключения
        this.messageSound = new Audio('../static/sound/message-fx.mp3');
        this.messageSound.volume = 0.37;
        this.pendingAttachments = [];
        this.isSending = false;
        this.maxAttachments = 10;
        this.openMenuMessageId = null;
        this.editingMessageId = null;
        this.editDraftText = '';
        this.editDraftAttachments = [];
        this.replyingToMessageId = null;
        this.stickChatToBottom = true;
        this.chatBottomThreshold = 48;
        this.hasUnreadBelow = false;
        this.lastReadId = 0;
        this.unreadAnchorId = null;
        this.wasChatOpen = false;
        this.loadingHistory = false;
        this.markReadTimer = null;
        this.pendingReadId = 0;
        window.electronChatOpen = window.electronChatOpen !== false;
        window.electronChatFocused = window.electronChatFocused !== false;
        this.chatUserScroll = false;
        this.chatPointerActive = false;
        this.suppressNextMessageClick = false;
        this.chatUserScrollTimer = null;
        this.chatContentResizeObserver = null;
        this.reactionEmojis = [];
        this.reactionEmojiSet = new Set();
        this.reactionEmojisPromise = null;
        this.reactionKeywords = {};
        this.reactionKeywordsPromise = null;
        this.reactionPickerSearch = null;
        this.reactionPickerBody = null;
        this.reactionPickerEmpty = null;
        this.reactionPickerButtons = [];
        this.recentReactionLimit = 26;
        this.maxReactionsPerUser = 4;
        this.openReactionMessageId = null;
        this.defaultInputPlaceholder = this.chatInput.getAttribute('placeholder') || '';
        this.defaultSendButtonText = this.sendMessageBtn.textContent;
        
        this.initEventListeners();
        this.initChatContentObserver();
        this.loadRecentMessages();
        this.ensureReactionEmojis();
        this.ensureReactionKeywords();
    }
    
    initEventListeners() {
        // Отправка сообщения по клику
        this.sendMessageBtn.addEventListener('click', () => this.sendMessage());
        
        // Отправка сообщения по Enter (без Shift)
        this.chatInput.addEventListener('keydown', (e) => {
            if (e.key === 'Enter' && !e.shiftKey) {
                e.preventDefault();
                this.sendMessage();
            }
        });
        
        // Прикрепление файла
        this.attachFileBtn.addEventListener('click', () => {
            this.fileInput.click();
            this.attachFileBtn.blur();
        });
        this.chatInput.addEventListener('input', () => this.resizeChatInput());
        this.resizeChatInput();
        this.fileInput.addEventListener('change', (e) => this.handleFileSelect(e));
        
        // Drag and drop для файлов на весь контейнер чата
        this.chatContainer.addEventListener('dragover', (e) => this.handleDragOver(e));
        this.chatContainer.addEventListener('dragleave', (e) => this.handleDragLeave(e));
        this.chatContainer.addEventListener('drop', (e) => this.handleFileDrop(e));
        
        // Вставка файлов через Ctrl+V (только для чата)
        this.pasteHandler = (e) => this.handlePaste(e);
        // Добавляем обработчик только на поле ввода чата
        this.chatInput.addEventListener('paste', this.pasteHandler);
        
        // Модальное окно
        this.closeModal.addEventListener('click', () => this.hideModal());
        this.modal.addEventListener('click', (e) => {
            if (this.modalDidPan) {
                this.modalDidPan = false;
                return;
            }
            if (e.target === this.modal || e.target === this.imageModalStage) {
                this.hideModal();
            }
        });
        this.imageModalToolbar.addEventListener('click', (e) => e.stopPropagation());
        this.modalCopyBtn.addEventListener('click', () => this.copyModalImage());
        this.modalZoomInBtn.addEventListener('click', () => this.zoomModalImage(this.modalScaleStep));
        this.modalZoomOutBtn.addEventListener('click', () => this.zoomModalImage(-this.modalScaleStep));
        this.modalImage.addEventListener('load', () => this.resetModalView());
        this.modalImage.addEventListener('mousedown', (e) => this.startModalPan(e));
        document.addEventListener('mousemove', (e) => this.moveModalPan(e));
        document.addEventListener('mouseup', () => this.stopModalPan());
        this.bindModalTouchGestures();
        window.addEventListener('resize', () => {
            if (this.modal.style.display === 'block') {
                this.applyModalTransform();
            }
        });
        
        // Закрытие модального окна по Escape
        document.addEventListener('keydown', (e) => {
            if (e.key === 'Escape') {
                this.hideModal();
                this.closeMessageMenus();
                this.closeReactionPicker();
                this.cancelMessageEdit();
                this.cancelMessageReply();
            }
        });

        document.addEventListener('click', (e) => {
            if (this.suppressNextMessageClick) {
                this.suppressNextMessageClick = false;
                return;
            }
            if (!e.target.closest('.chat-message-menu')) {
                this.closeMessageMenus();
            }
            if (!e.target.closest('.chat-reaction-picker') && !e.target.closest('.chat-reaction-add')) {
                this.closeReactionPicker();
            }
        });

        this.chatMessages.addEventListener('scroll', () => {
            this.closeMessageMenus();
            this.closeReactionPicker();
            this.handleChatScroll();
            this.scheduleMarkVisibleRead();
        });
        this.initReadPresenceListeners();
        this.chatMessages.addEventListener('wheel', () => this.markChatUserScroll(), { passive: true });
        this.chatMessages.addEventListener('touchmove', () => this.markChatUserScroll(), { passive: true });
        this.chatMessages.addEventListener('pointerdown', () => {
            this.chatPointerActive = true;
        });
        window.addEventListener('pointerup', () => {
            this.chatPointerActive = false;
        });
        window.addEventListener('pointercancel', () => {
            this.chatPointerActive = false;
        });

        if (this.chatScrollBottomBtn) {
            this.chatScrollBottomBtn.addEventListener('click', () => this.scrollToBottom({ force: true }));
        }

        window.addEventListener('resize', () => {
            if (this.stickChatToBottom) {
                this.scrollToBottom({ force: true });
                return;
            }
            this.updateChatScrollBottomButton();
        });

        if (this.chatEditCancelBtn) {
            this.chatEditCancelBtn.addEventListener('click', () => this.cancelMessageEdit());
        }

        if (this.chatReplyCancelBtn) {
            this.chatReplyCancelBtn.addEventListener('click', () => this.cancelMessageReply());
        }
    }
    
    async sendMessage() {
        if (this.editingMessageId != null) {
            await this.saveMessageEdit(this.editingMessageId, this.chatInput.value);
            return;
        }

        const content = this.chatInput.value.trim();
        if ((!content && this.pendingAttachments.length === 0) || this.isSending) {
            return;
        }
        
        if (!this.ws || this.ws.readyState !== WebSocket.OPEN) {
            this.showSystemMessage('Ошибка: нет подключения к серверу');
            console.log('❌ WebSocket не подключен, состояние:', this.ws ? this.ws.readyState : 'не определено');
            return;
        }

        this.isSending = true;
        this.sendMessageBtn.disabled = true;
        
        try {
            const replyPayload = this.replyingToMessageId != null
                ? { reply_to: this.replyingToMessageId }
                : {};

            if (this.pendingAttachments.length === 0) {
                this.ws.send(JSON.stringify({
                    type: 'chat_message',
                    content: content,
                    message_type: 'text',
                    ...replyPayload,
                }));
            } else {
                const attachments = [];
                for (const attachment of this.pendingAttachments) {
                    const uploaded = await this.uploadAttachment(attachment.file);
                    attachments.push({
                        url: uploaded.url,
                        kind: uploaded.kind,
                    });
                }

                this.ws.send(JSON.stringify({
                    type: 'chat_message',
                    content: content,
                    message_type: 'mixed',
                    attachments: attachments,
                    ...replyPayload,
                }));
            }
            
            this.chatInput.value = '';
            this.resizeChatInput();
            this.clearPendingAttachments();
            this.finishMessageReply();
            
            console.log('✓ Сообщение отправлено в глобальный чат');
        } catch (error) {
            console.error('❌ Ошибка отправки сообщения:', error);
            this.showSystemMessage(error.message || 'Ошибка отправки сообщения');
        } finally {
            this.isSending = false;
            this.sendMessageBtn.disabled = false;
        }
    }
    
    async handleFileSelect(event) {
        const files = Array.from(event.target.files);
        this.addPendingFiles(files);
        event.target.value = '';
    }
    
    async handleFileDrop(event) {
        event.preventDefault();
        this.chatContainer.classList.remove('dragover');
        this.dragOverlay.style.display = 'none';
        
        const files = Array.from(event.dataTransfer.files);
        this.addPendingFiles(files);
    }
    
    handleDragOver(event) {
        event.preventDefault();
        this.chatContainer.classList.add('dragover');
        this.dragOverlay.style.display = 'flex';
    }
    
    handleDragLeave(event) {
        event.preventDefault();
        if (!this.chatContainer.contains(event.relatedTarget)) {
            this.chatContainer.classList.remove('dragover');
            this.dragOverlay.style.display = 'none';
        }
    }
    
    async handlePaste(event) {
        const items = event.clipboardData.items;
        const files = [];
        
        for (let item of items) {
            if (item.type.indexOf('image') !== -1 || item.type.indexOf('video') !== -1) {
                const file = item.getAsFile();
                if (file) {
                    files.push(file);
                }
            }
        }
        
        if (files.length > 0) {
            // Полностью предотвращаем стандартное поведение браузера при вставке файлов
            event.preventDefault();
            event.stopPropagation();
            this.addPendingFiles(files);
        }
    }

    addPendingFiles(files) {
        if (!files || files.length === 0) {
            return;
        }

        for (const rawFile of files) {
            if (this.pendingAttachments.length >= this.maxAttachments) {
                this.showSystemMessage(`Можно прикрепить не больше ${this.maxAttachments} файлов`);
                break;
            }

            const file = this.normalizeAttachmentFile(rawFile);
            const isImage = file.type.startsWith('image/');
            const isVideo = file.type.startsWith('video/');

            if (!isImage && !isVideo) {
                this.showSystemMessage(`Ошибка: неподдерживаемый тип файла ${file.name}`);
                continue;
            }

            if (file.size > 50 * 1024 * 1024) {
                this.showSystemMessage(`Ошибка: файл ${file.name} слишком большой (макс 50MB)`);
                continue;
            }

            this.pendingAttachments.push({
                id: `${Date.now()}-${Math.random().toString(16).slice(2)}`,
                file: file,
                previewUrl: URL.createObjectURL(file),
                kind: isImage ? 'image' : 'video',
            });
        }

        this.renderPendingAttachments();
        this.chatInput.focus();
    }

    normalizeAttachmentFile(file) {
        if (file.name) {
            return file;
        }

        const extension = (file.type.split('/')[1] || 'png').split(';')[0];
        return new File([file], `paste.${extension}`, { type: file.type });
    }

    renderPendingAttachments() {
        if (!this.chatAttachments) {
            return;
        }

        this.chatAttachments.replaceChildren();

        if (this.pendingAttachments.length === 0) {
            this.chatAttachments.hidden = true;
            return;
        }

        this.chatAttachments.hidden = false;

        this.pendingAttachments.forEach((attachment) => {
            const preview = document.createElement('div');
            preview.className = 'chat-attachment-preview';

            if (attachment.kind === 'image') {
                const img = document.createElement('img');
                img.src = attachment.previewUrl;
                img.alt = (attachment.file && attachment.file.name) || 'Изображение';
                preview.appendChild(img);
            } else {
                const video = document.createElement('video');
                video.src = attachment.previewUrl;
                video.muted = true;
                video.preload = 'metadata';
                preview.appendChild(video);
            }

            const removeBtn = document.createElement('button');
            removeBtn.type = 'button';
            removeBtn.className = 'chat-attachment-remove';
            removeBtn.title = 'Убрать вложение';
            removeBtn.textContent = '×';
            removeBtn.addEventListener('click', () => this.removePendingAttachment(attachment.id));
            preview.appendChild(removeBtn);

            this.chatAttachments.appendChild(preview);
        });
    }

    revokeAttachmentPreview(attachment) {
        if (attachment && !attachment.existing && attachment.previewUrl) {
            URL.revokeObjectURL(attachment.previewUrl);
        }
    }

    removePendingAttachment(attachmentId) {
        const attachment = this.pendingAttachments.find((item) => item.id === attachmentId);
        this.revokeAttachmentPreview(attachment);
        this.pendingAttachments = this.pendingAttachments.filter((item) => item.id !== attachmentId);
        this.renderPendingAttachments();
    }

    clearPendingAttachments() {
        this.pendingAttachments.forEach((attachment) => {
            this.revokeAttachmentPreview(attachment);
        });
        this.pendingAttachments = [];
        this.renderPendingAttachments();
    }

    getMessageAttachments(messageData) {
        const normalized = this.normalizeMessageData(messageData || {});
        if (normalized.type === 'media' || normalized.message_type === 'media') {
            return normalized.content
                ? [{ url: normalized.content, kind: this.getMediaKindFromUrl(normalized.content) }]
                : [];
        }
        return Array.isArray(normalized.attachments) ? normalized.attachments : [];
    }

    createExistingPendingAttachment(attachment) {
        const mediaUrl = attachment.url;
        return {
            id: `existing-${mediaUrl}-${Math.random().toString(16).slice(2)}`,
            existing: true,
            url: mediaUrl,
            kind: attachment.kind || this.getMediaKindFromUrl(mediaUrl),
            previewUrl: `${window.BACKEND_URL}${mediaUrl}`,
            file: null,
        };
    }

    async collectEditAttachments() {
        const attachments = [];
        for (const attachment of this.pendingAttachments) {
            if (attachment.existing && attachment.url) {
                attachments.push({
                    url: attachment.url,
                    kind: attachment.kind,
                });
                continue;
            }

            const uploaded = await this.uploadAttachment(attachment.file);
            attachments.push({
                url: uploaded.url,
                kind: uploaded.kind,
            });
        }
        return attachments;
    }

    async uploadAttachment(file) {
        const formData = new FormData();
        formData.append('file', file, file.name || 'paste.png');

        const response = await fetch(`${window.BACKEND_URL}/api/upload?user=${this.currentUserUUID}&attach=1`, {
            method: 'POST',
            body: formData
        });

        const raw = await response.text();
        let data;
        try {
            data = JSON.parse(raw);
        } catch (error) {
            throw new Error(
                response.status === 413
                    ? `Файл ${file.name} слишком большой (макс 50MB)`
                    : `Не удалось загрузить ${file.name}`
            );
        }
        if (data.status !== 'ok' || !data.file || !data.file.url) {
            throw new Error(data.error || `Не удалось загрузить ${file.name}`);
        }

        return {
            url: data.file.url,
            kind: data.file.type === 'video' ? 'video' : 'image',
        };
    }
    
    displayMessage(messageData) {
        const messageElement = this.createMessageElement(messageData);
        this.chatMessages.appendChild(messageElement);
        this.observeChatContentElement(messageElement);
        if (this.loadingHistory) {
            return;
        }
        const shouldMarkUnread = !this.stickChatToBottom;
        this.scrollToBottom();
        if (shouldMarkUnread) {
            this.setChatUnreadBadge(true);
        }
        this.scheduleMarkVisibleRead();
    }
    
    createMessageElement(messageData) {
        const messageBlock = document.createElement('div');
        messageBlock.className = 'chat-message-block';
        if (messageData.id != null) {
            messageBlock.dataset.messageId = String(messageData.id);
        }

        const messageStack = document.createElement('div');
        messageStack.className = 'chat-message-stack';

        const messageDiv = document.createElement('div');
        messageDiv.className = 'chat-message';
        
        // Проверяем, свое ли это сообщение
        const isOwn = messageData.isOwn || (messageData.user_uuid === this.currentUserUUID);
        if (isOwn) {
            messageBlock.classList.add('own');
            messageDiv.classList.add('own');
        }
        
        // Аватар
        const avatar = document.createElement('div');
        avatar.className = 'chat-message-avatar';
        
        const img = new Image();
        const avatarUrl = `${window.BACKEND_URL}/static/avatars/${messageData.user_uuid}_avatar.jpg`
        img.src = avatarUrl;
        img.onload = () => {
            // Картинка есть, ставим её
            avatar.style.backgroundImage = `url(${avatarUrl})`;
            avatar.style.backgroundSize = 'cover';
            avatar.style.backgroundPosition = 'center';
            avatar.textContent = '';
        };

        img.onerror = () => {
            // Ошибка — ставим только цвет и букву
            avatar.style.background = 'hsl(248, 53%, 58%)';
            avatar.textContent = (messageData.username || 'U').charAt(0).toUpperCase();
        };
        
        // Контент
        const content = document.createElement('div');
        content.className = 'chat-message-content';
        
        // Имя пользователя
        const header = document.createElement('div');
        header.className = 'chat-message-header';

        const username = document.createElement('div');
        username.className = 'chat-message-username';
        username.textContent = messageData.username || 'Unknown';
        header.appendChild(username);

        const normalizedMessage = this.normalizeMessageData(messageData);
        messageBlock._chatMessage = normalizedMessage;
        messageDiv._chatMessage = normalizedMessage;

        // Текст/медиа
        const text = document.createElement('div');
        text.className = 'chat-message-text';
        
        // Время
        const time = document.createElement('div');
        time.className = 'chat-message-time';
        const messageTime = new Date(messageData.datetime);
        const formattedDate = chatDateFormatter.format(messageTime);
        time.textContent = normalizedMessage.edited ? `(изменено) ${formattedDate}` : formattedDate;
        
        content.appendChild(header);

        // Если это медиа-сообщение
        if (normalizedMessage.type === 'media' || normalizedMessage.message_type === 'media') {
            messageDiv.classList.add('media-message');
            this.renderMediaAttachment(text, normalizedMessage.content, this.getMediaKindFromUrl(normalizedMessage.content));
        } else if (normalizedMessage.type === 'mixed' || normalizedMessage.message_type === 'mixed') {
            messageDiv.classList.add('media-message');
            if (normalizedMessage.content) {
                this.renderMessageText(text, normalizedMessage.content);
            }
            if (normalizedMessage.attachments && normalizedMessage.attachments.length > 0) {
                const attachmentsContainer = document.createElement('div');
                attachmentsContainer.className = 'chat-message-attachments';
                normalizedMessage.attachments.forEach((attachment) => {
                    this.renderMediaAttachment(
                        attachmentsContainer,
                        attachment.url,
                        attachment.kind || this.getMediaKindFromUrl(attachment.url)
                    );
                });
                text.appendChild(attachmentsContainer);
            }
        } else {
            // Текстовое сообщение
            this.renderMessageText(text, normalizedMessage.content);
        }
        
        content.appendChild(text);
        content.appendChild(time);
        
        messageDiv.appendChild(content);

        const replyQuote = this.createReplyQuote(
            normalizedMessage.reply
            || (normalizedMessage.reply_to != null
                ? { id: normalizedMessage.reply_to, deleted: true }
                : null)
        );
        if (replyQuote) {
            messageBlock.classList.add('has-reply');
            messageStack.classList.add('has-reply');
            messageStack.appendChild(replyQuote);
        }
        messageStack.appendChild(messageDiv);
        messageBlock.appendChild(avatar);
        messageBlock.appendChild(messageStack);
        messageBlock.appendChild(this.createReactionBar(normalizedMessage));

        if (messageData.id != null) {
            messageBlock.appendChild(this.createMessageMenu(normalizedMessage, isOwn));
            messageBlock.addEventListener('contextmenu', (event) => {
                event.preventDefault();
                event.stopPropagation();
                this.openMessageMenu(messageData.id, event.clientX, event.clientY);
            });
            this.bindMessageLongPress(messageBlock, messageData.id);
        }
        
        return messageBlock;
    }

    normalizeMessageData(messageData) {
        const messageType = messageData.type || messageData.message_type;
        if (messageType !== 'mixed') {
            return messageData;
        }

        let text = '';
        let attachments = Array.isArray(messageData.attachments) ? messageData.attachments : [];

        if (typeof messageData.content === 'string') {
            try {
                const parsed = JSON.parse(messageData.content);
                if (parsed && typeof parsed === 'object') {
                    text = parsed.text || '';
                    if (!attachments.length && Array.isArray(parsed.attachments)) {
                        attachments = parsed.attachments;
                    }
                } else {
                    text = messageData.content;
                }
            } catch (error) {
                text = messageData.content;
            }
        } else if (messageData.content && typeof messageData.content === 'object') {
            text = messageData.content.text || '';
            if (!attachments.length && Array.isArray(messageData.content.attachments)) {
                attachments = messageData.content.attachments;
            }
        }

        return {
            ...messageData,
            type: 'mixed',
            content: text,
            attachments: attachments,
        };
    }

    getMediaKindFromUrl(mediaUrl) {
        const fileExt = String(mediaUrl || '').split('.').pop().toLowerCase();
        if (['jpg', 'jpeg', 'png', 'gif', 'webp', 'bmp', 'svg'].includes(fileExt)) {
            return 'image';
        }
        if (['mp4', 'webm', 'ogg', 'avi', 'mov', 'wmv', 'flv', 'mkv'].includes(fileExt)) {
            return 'video';
        }
        return 'file';
    }

    renderMediaAttachment(container, mediaUrl, kind) {
        if (!mediaUrl) {
            return;
        }

        if (kind === 'image') {
            const mediaContainer = document.createElement('div');
            mediaContainer.className = 'chat-media';

            const img = document.createElement('img');
            img.alt = 'Изображение';
            img.loading = 'lazy';
            img.addEventListener('load', () => {
                this.pinChatToBottomAfterLayout();
            }, { once: true });
            img.src = `${window.BACKEND_URL}${mediaUrl}`;
            img.addEventListener('click', () => this.showModal(`${window.BACKEND_URL}${mediaUrl}`));

            mediaContainer.appendChild(img);
            container.appendChild(mediaContainer);
            return;
        }

        if (kind === 'video') {
            const mediaContainer = document.createElement('div');
            mediaContainer.className = 'chat-media';

            const video = document.createElement('video');
            video.controls = true;
            video.autoplay = false;
            video.preload = 'metadata';
            video.addEventListener('loadedmetadata', () => {
                this.pinChatToBottomAfterLayout();
            }, { once: true });
            video.addEventListener('loadeddata', () => {
                this.pinChatToBottomAfterLayout();
            }, { once: true });
            video.src = `${window.BACKEND_URL}${mediaUrl}`;

            mediaContainer.appendChild(video);
            container.appendChild(mediaContainer);
            return;
        }

        container.appendChild(document.createTextNode(`${window.BACKEND_URL}${mediaUrl}`));
    }

    renderMessageText(container, content) {
        const text = content == null ? '' : String(content);
        container.replaceChildren();

        const urlPattern = new RegExp(CHAT_URL_PATTERN);
        let lastIndex = 0;
        let match;

        while ((match = urlPattern.exec(text)) !== null) {
            const rawMatch = match[0];
            const trimmedUrl = trimChatUrlMatch(rawMatch);
            const trailingText = rawMatch.slice(trimmedUrl.length);
            const absoluteUrl = toAbsoluteChatUrl(trimmedUrl);

            if (match.index > lastIndex) {
                container.appendChild(document.createTextNode(text.slice(lastIndex, match.index)));
            }

            let parsedUrl = null;
            try {
                parsedUrl = new URL(absoluteUrl);
            } catch (error) {
                parsedUrl = null;
            }

            if (!parsedUrl || (parsedUrl.protocol !== 'http:' && parsedUrl.protocol !== 'https:')) {
                container.appendChild(document.createTextNode(rawMatch));
            } else {
                const link = document.createElement('a');
                const originalHref = /^https?:\/\//i.test(trimmedUrl) ? trimmedUrl : absoluteUrl;
                link.className = 'chat-message-link';
                link.href = originalHref;
                link.target = '_blank';
                link.rel = 'noopener noreferrer';
                link.title = originalHref;
                link.textContent = getChatUrlDomain(absoluteUrl);
                container.appendChild(link);

                if (trailingText) {
                    container.appendChild(document.createTextNode(trailingText));
                }
            }

            lastIndex = match.index + rawMatch.length;
        }

        if (lastIndex < text.length) {
            container.appendChild(document.createTextNode(text.slice(lastIndex)));
        }
    }
    
    showSystemMessage(text) {
        const messageDiv = document.createElement('div');
        messageDiv.className = 'chat-message system';
        messageDiv.innerHTML = `
            <div class="chat-message-content">
                <div class="chat-message-text" style="color: #999; font-style: italic; text-align: center;">
                    ${text}
                </div>
            </div>
        `;
        this.chatMessages.appendChild(messageDiv);
        this.observeChatContentElement(messageDiv);
        this.scrollToBottom();
    }

    initChatContentObserver() {
        if (typeof ResizeObserver !== 'function' || !this.chatMessages) {
            return;
        }

        this.chatContentResizeObserver = new ResizeObserver(() => {
            if (this.stickChatToBottom) {
                this.scrollToBottom({ force: true });
                return;
            }
            this.updateChatScrollBottomButton();
        });
        this.chatContentResizeObserver.observe(this.chatMessages);
    }

    observeChatContentElement(element) {
        if (this.chatContentResizeObserver && element) {
            this.chatContentResizeObserver.observe(element);
        }
    }

    resetChatContentObserver() {
        if (!this.chatContentResizeObserver) {
            return;
        }
        this.chatContentResizeObserver.disconnect();
        this.chatContentResizeObserver.observe(this.chatMessages);
        Array.from(this.chatMessages.children).forEach((child) => {
            this.chatContentResizeObserver.observe(child);
        });
    }

    markChatUserScroll() {
        this.chatUserScroll = true;
        if (this.chatUserScrollTimer) {
            clearTimeout(this.chatUserScrollTimer);
        }
        this.chatUserScrollTimer = setTimeout(() => {
            this.chatUserScroll = false;
            this.chatUserScrollTimer = null;
        }, 180);
    }

    isChatUserScrolling() {
        return this.chatUserScroll || this.chatPointerActive;
    }

    handleChatScroll() {
        if (this.isChatUserScrolling()) {
            this.syncChatStickToBottom();
            return;
        }

        if (this.stickChatToBottom && !this.isChatNearBottom()) {
            this.scrollToBottom({ force: true });
            return;
        }

        this.syncChatStickToBottom();
    }

    pinChatToBottomAfterLayout() {
        this.scrollToBottom();
        requestAnimationFrame(() => {
            this.scrollToBottom();
        });
    }
    
    isChatNearBottom() {
        const distanceFromBottom = this.chatMessages.scrollHeight
            - this.chatMessages.scrollTop
            - this.chatMessages.clientHeight;
        return distanceFromBottom <= this.chatBottomThreshold;
    }

    syncChatStickToBottom() {
        this.stickChatToBottom = this.isChatNearBottom();
        if (this.stickChatToBottom) {
            this.setChatUnreadBadge(false);
        }
        this.updateChatScrollBottomButton();
        this.scheduleMarkVisibleRead();
    }

    setChatUnreadBadge(hasUnread) {
        this.hasUnreadBelow = Boolean(hasUnread);
        if (this.chatScrollBottomUnread) {
            this.chatScrollBottomUnread.hidden = !this.hasUnreadBelow;
        }
    }

    updateChatScrollBottomButton() {
        if (!this.chatScrollBottomBtn) {
            return;
        }
        this.chatScrollBottomBtn.hidden = this.isChatNearBottom();
        if (this.chatScrollBottomUnread) {
            this.chatScrollBottomUnread.hidden = !this.hasUnreadBelow;
        }
    }

    scrollToBottom(options = {}) {
        const force = Boolean(options && options.force);
        if (!force && !this.stickChatToBottom) {
            this.updateChatScrollBottomButton();
            return;
        }
        this.chatMessages.scrollTop = this.chatMessages.scrollHeight;
        this.stickChatToBottom = true;
        this.setChatUnreadBadge(false);
        this.updateChatScrollBottomButton();
    }
    
    setWebSocket(websocket) {
        this.ws = websocket;
        console.log('✓ WebSocket установлен в ChatManager');
    }
    
    showModal(imageUrl) {
        this.resetModalView();
        this.modalImage.crossOrigin = 'anonymous';
        this.modalImage.src = imageUrl;
        this.modal.style.display = 'block';
        document.body.style.overflow = 'hidden';
    }
    
    hideModal() {
        this.stopModalPan();
        this.modal.style.display = 'none';
        document.body.style.overflow = 'hidden';
        this.modalImage.removeAttribute('src');
        this.resetModalView();
    }

    resetModalView() {
        this.modalScale = 1;
        this.modalPanX = 0;
        this.modalPanY = 0;
        this.applyModalTransform();
    }

    getModalFitSize() {
        const naturalWidth = this.modalImage.naturalWidth || 1;
        const naturalHeight = this.modalImage.naturalHeight || 1;
        const maxWidth = window.innerWidth * 0.9;
        const maxHeight = window.innerHeight * 0.9;
        const ratio = Math.min(maxWidth / naturalWidth, maxHeight / naturalHeight, 1);
        return {
            width: naturalWidth * ratio,
            height: naturalHeight * ratio,
        };
    }

    canPanModalImage() {
        const fitSize = this.getModalFitSize();
        return (fitSize.width * this.modalScale) > window.innerWidth
            || (fitSize.height * this.modalScale) > window.innerHeight;
    }

    clampModalPan() {
        const fitSize = this.getModalFitSize();
        const displayedWidth = fitSize.width * this.modalScale;
        const displayedHeight = fitSize.height * this.modalScale;
        const maxPanX = Math.max(0, (displayedWidth - window.innerWidth) / 2);
        const maxPanY = Math.max(0, (displayedHeight - window.innerHeight) / 2);
        this.modalPanX = Math.min(maxPanX, Math.max(-maxPanX, this.modalPanX));
        this.modalPanY = Math.min(maxPanY, Math.max(-maxPanY, this.modalPanY));
    }

    applyModalTransform() {
        if (!this.modalImage) {
            return;
        }

        const fitSize = this.getModalFitSize();
        this.modalImage.style.width = `${fitSize.width * this.modalScale}px`;
        this.modalImage.style.height = `${fitSize.height * this.modalScale}px`;
        this.modalImage.style.maxWidth = 'none';
        this.modalImage.style.maxHeight = 'none';
        this.clampModalPan();
        this.modalImage.style.transform = `translate(${this.modalPanX}px, ${this.modalPanY}px)`;
        this.modalImage.classList.toggle('can-pan', this.canPanModalImage());
        this.modalZoomOutBtn.disabled = this.modalScale <= this.modalMinScale;
        this.modalZoomInBtn.disabled = this.modalScale >= this.modalMaxScale;
    }

    zoomModalImage(delta) {
        const nextScale = Math.min(
            this.modalMaxScale,
            Math.max(this.modalMinScale, Number((this.modalScale + delta).toFixed(2)))
        );
        this.modalScale = nextScale;
        if (!this.canPanModalImage()) {
            this.modalPanX = 0;
            this.modalPanY = 0;
        }
        this.applyModalTransform();
    }

    startModalPan(event) {
        if ((event.button != null && event.button !== 0) || !this.canPanModalImage()) {
            return;
        }

        const point = this.getModalPointer(event);
        if (!point) {
            return;
        }

        event.preventDefault();
        this.modalDragging = true;
        this.modalDidPan = false;
        this.modalDragStartX = point.clientX;
        this.modalDragStartY = point.clientY;
        this.modalPanStartX = this.modalPanX;
        this.modalPanStartY = this.modalPanY;
        this.modalImage.classList.add('is-panning');
    }

    moveModalPan(event) {
        if (!this.modalDragging) {
            return;
        }

        const point = this.getModalPointer(event);
        if (!point) {
            return;
        }

        this.modalPanX = this.modalPanStartX + (point.clientX - this.modalDragStartX);
        this.modalPanY = this.modalPanStartY + (point.clientY - this.modalDragStartY);
        if (Math.abs(point.clientX - this.modalDragStartX) > 3 || Math.abs(point.clientY - this.modalDragStartY) > 3) {
            this.modalDidPan = true;
        }
        this.applyModalTransform();
    }

    getModalPointer(event) {
        if (event.touches && event.touches.length) {
            return event.touches[0];
        }
        if (event.changedTouches && event.changedTouches.length) {
            return event.changedTouches[0];
        }
        if (typeof event.clientX === 'number') {
            return event;
        }
        return null;
    }

    bindModalTouchGestures() {
        this.modalPinchStartDistance = 0;
        this.modalPinchStartScale = 1;

        this.modalImage.addEventListener('touchstart', (event) => {
            if (event.touches.length === 2) {
                event.preventDefault();
                this.stopModalPan();
                this.modalPinchStartDistance = this.getTouchDistance(event.touches);
                this.modalPinchStartScale = this.modalScale;
                return;
            }
            if (event.touches.length === 1) {
                this.startModalPan(event);
            }
        }, { passive: false });

        this.modalImage.addEventListener('touchmove', (event) => {
            if (event.touches.length === 2 && this.modalPinchStartDistance) {
                event.preventDefault();
                const distance = this.getTouchDistance(event.touches);
                const nextScale = this.modalPinchStartScale * (distance / this.modalPinchStartDistance);
                this.modalScale = Math.min(
                    this.modalMaxScale,
                    Math.max(this.modalMinScale, Number(nextScale.toFixed(2)))
                );
                if (!this.canPanModalImage()) {
                    this.modalPanX = 0;
                    this.modalPanY = 0;
                }
                this.modalDidPan = true;
                this.applyModalTransform();
                return;
            }
            if (this.modalDragging) {
                event.preventDefault();
                this.moveModalPan(event);
            }
        }, { passive: false });

        this.modalImage.addEventListener('touchend', () => {
            this.modalPinchStartDistance = 0;
            this.stopModalPan();
        });
        this.modalImage.addEventListener('touchcancel', () => {
            this.modalPinchStartDistance = 0;
            this.stopModalPan();
        });
    }

    getTouchDistance(touches) {
        const dx = touches[0].clientX - touches[1].clientX;
        const dy = touches[0].clientY - touches[1].clientY;
        return Math.hypot(dx, dy) || 1;
    }

    bindMessageLongPress(messageBlock, messageId) {
        let timer = null;
        let startX = 0;
        let startY = 0;

        const clearTimer = () => {
            if (timer) {
                clearTimeout(timer);
                timer = null;
            }
        };

        messageBlock.addEventListener('touchstart', (event) => {
            if (event.touches.length !== 1) {
                clearTimer();
                return;
            }
            const touch = event.touches[0];
            startX = touch.clientX;
            startY = touch.clientY;
            clearTimer();
            timer = setTimeout(() => {
                timer = null;
                this.suppressNextMessageClick = true;
                this.openMessageMenu(messageId, startX, startY);
            }, 420);
        }, { passive: true });

        messageBlock.addEventListener('touchmove', (event) => {
            if (!timer || !event.touches.length) {
                return;
            }
            const touch = event.touches[0];
            if (Math.abs(touch.clientX - startX) > 10 || Math.abs(touch.clientY - startY) > 10) {
                clearTimer();
            }
        }, { passive: true });

        messageBlock.addEventListener('touchend', clearTimer);
        messageBlock.addEventListener('touchcancel', clearTimer);
    }

    stopModalPan() {
        if (!this.modalDragging) {
            return;
        }

        this.modalDragging = false;
        this.modalImage.classList.remove('is-panning');
    }

    async copyModalImage() {
        if (!this.modalImage.src) {
            return;
        }

        try {
            const blob = await this.getModalImageBlob();
            if (window.electronAPI && typeof window.electronAPI.copyImagePng === 'function') {
                const bytes = new Uint8Array(await blob.arrayBuffer());
                await window.electronAPI.copyImagePng(bytes);
            } else if (navigator.clipboard && window.ClipboardItem) {
                await navigator.clipboard.write([
                    new ClipboardItem({ 'image/png': blob }),
                ]);
            } else {
                throw new Error('Clipboard API is unavailable');
            }
            this.modalCopyBtn.title = 'Скопировано';
            setTimeout(() => {
                this.modalCopyBtn.title = 'Скопировать картинку';
            }, 1500);
        } catch (error) {
            console.error('Не удалось скопировать картинку:', error);
            this.showSystemMessage('Не удалось скопировать картинку');
        }
    }

    async getModalImageBlob() {
        const image = this.modalImage;
        if (!image.complete || !image.naturalWidth) {
            await new Promise((resolve, reject) => {
                image.addEventListener('load', resolve, { once: true });
                image.addEventListener('error', reject, { once: true });
            });
        }

        const canvas = document.createElement('canvas');
        canvas.width = image.naturalWidth;
        canvas.height = image.naturalHeight;
        const context = canvas.getContext('2d');
        context.drawImage(image, 0, 0);

        const blob = await new Promise((resolve) => canvas.toBlob(resolve, 'image/png'));
        if (!blob) {
            throw new Error('Не удалось подготовить картинку');
        }
        return blob;
    }
    
    async loadRecentMessages() {
        try {
            const response = await fetch(`${window.BACKEND_URL}/api/messages?user=${currentUserUUID}&limit=50`);
            const data = await response.json();
            
            if (data.status === 'ok') {
                this.chatMessages.innerHTML = '';
                this.resetChatContentObserver();
                this.stickChatToBottom = true;
                this.loadingHistory = true;
                
                const messages = data.messages.reverse();
                const maxLoadedId = messages.reduce((maxId, msg) => Math.max(maxId, Number(msg.id) || 0), 0);
                this.lastReadId = data.last_read_id != null ? Number(data.last_read_id) || 0 : maxLoadedId;
                this.unreadAnchorId = this.findFirstUnreadId(messages);
                messages.forEach(msg => {
                    if (msg.user_uuid === this.currentUserUUID) {
                        msg.isOwn = true;
                    }
                    this.displayMessage(this.normalizeMessageData(msg));
                });
                this.loadingHistory = false;
                this.insertUnreadDivider();
                if (this.unreadAnchorId) {
                    this.stickChatToBottom = false;
                    this.scrollUnreadAnchorToCenter();
                    requestAnimationFrame(() => this.scrollUnreadAnchorToCenter());
                } else {
                    this.scrollToBottom({ force: true });
                    this.pinChatToBottomAfterLayout();
                }
                this.updateChatPresence();
                this.scheduleMarkVisibleRead();
            }
        } catch (error) {
            this.loadingHistory = false;
            console.error('Failed to load messages:', error);
        }
    }
    
    // Обработчик сообщений от WebSocket
    handleChatMessage(data) {
        console.log('📨 ChatManager получил сообщение:', data);
        
        // Проверяем, свое ли это сообщение
        const isOwn = (data.user_uuid === this.currentUserUUID);
        
        this.displayMessage(this.normalizeMessageData({
            id: data.id,
            type: data.message_type,
            content: data.content,
            attachments: data.attachments,
            username: data.username,
            user_uuid: data.user_uuid,
            datetime: data.datetime,
            reply_to: data.reply_to,
            reply: data.reply,
            reactions: data.reactions || [],
            isOwn: isOwn
        }));

        if (!isOwn) {
            this.playMessageSound();
        } else if (data.id) {
            this.markMessagesRead(Number(data.id));
        }
    }

    initReadPresenceListeners() {
        const refresh = () => {
            const becameVisible = this.isChatOpen() && !this.wasChatOpen;
            this.wasChatOpen = this.isChatOpen();
            this.updateChatPresence();
            if (becameVisible) {
                this.restoreUnreadPosition();
            }
            this.scheduleMarkVisibleRead();
        };
        document.addEventListener('visibilitychange', refresh);
        window.addEventListener('focus', refresh);
        window.addEventListener('blur', refresh);
        if (window.electronAPI && typeof window.electronAPI.onWindowState === 'function') {
            window.electronAPI.onWindowState((state) => {
                window.electronChatOpen = Boolean(state && state.open);
                window.electronChatFocused = Boolean(state && state.focused);
                refresh();
            });
            if (typeof window.electronAPI.getWindowState === 'function') {
                window.electronAPI.getWindowState().then((state) => {
                    window.electronChatOpen = Boolean(state && state.open);
                    window.electronChatFocused = Boolean(state && state.focused);
                    refresh();
                }).catch(() => {});
            }
        }
    }

    isChatOpen() {
        if (document.visibilityState !== 'visible') {
            return false;
        }
        if (window.electronAPI) {
            return window.electronChatOpen !== false;
        }
        return true;
    }

    isChatFocused() {
        if (!this.isChatOpen()) {
            return false;
        }
        if (window.electronAPI) {
            return window.electronChatFocused === true;
        }
        return document.hasFocus();
    }

    updateChatPresence() {
        if (typeof sendWsMessage === 'function') {
            sendWsMessage({
                type: 'chat_presence',
                visible: this.isChatOpen(),
            });
        }
    }

    findFirstUnreadId(messages) {
        const unread = messages.find((msg) => {
            const id = Number(msg.id) || 0;
            return id > this.lastReadId && msg.user_uuid !== this.currentUserUUID;
        });
        return unread ? Number(unread.id) : null;
    }

    restoreUnreadPosition() {
        const messages = Array.from(this.chatMessages.querySelectorAll('.chat-message-block[data-message-id]')).map((element) => ({
            id: Number(element.dataset.messageId) || 0,
            user_uuid: element.classList.contains('own') ? this.currentUserUUID : '',
        }));
        this.unreadAnchorId = this.findFirstUnreadId(messages);
        this.insertUnreadDivider();
        if (this.unreadAnchorId) {
            this.stickChatToBottom = false;
            this.scrollUnreadAnchorToCenter();
            requestAnimationFrame(() => this.scrollUnreadAnchorToCenter());
        }
    }

    insertUnreadDivider() {
        const existing = this.chatMessages.querySelector('.chat-unread-divider');
        if (existing) {
            existing.remove();
        }
        if (!this.unreadAnchorId) {
            return;
        }
        const target = this.chatMessages.querySelector(`[data-message-id="${this.unreadAnchorId}"]`);
        if (!target) {
            return;
        }
        const divider = document.createElement('div');
        divider.className = 'chat-unread-divider';
        divider.innerHTML = '<span>Непрочитанные сообщения</span>';
        this.chatMessages.insertBefore(divider, target);
    }

    scrollUnreadAnchorToCenter() {
        if (!this.unreadAnchorId) {
            return;
        }
        const target = this.chatMessages.querySelector(`[data-message-id="${this.unreadAnchorId}"]`);
        if (!target) {
            return;
        }
        const wrapRect = this.chatMessages.getBoundingClientRect();
        const targetRect = target.getBoundingClientRect();
        const delta = (targetRect.top - wrapRect.top) - (wrapRect.height / 2) + (targetRect.height / 2);
        this.chatMessages.scrollTop += delta;
        this.stickChatToBottom = this.isChatNearBottom();
        this.updateChatScrollBottomButton();
    }

    getMaxVisibleMessageId() {
        const wrapRect = this.chatMessages.getBoundingClientRect();
        let maxId = 0;
        this.chatMessages.querySelectorAll('.chat-message-block[data-message-id]').forEach((element) => {
            const rect = element.getBoundingClientRect();
            if (rect.bottom > wrapRect.top && rect.top < wrapRect.bottom) {
                maxId = Math.max(maxId, Number(element.dataset.messageId) || 0);
            }
        });
        return maxId;
    }

    scheduleMarkVisibleRead() {
        if (!this.isChatFocused()) {
            return;
        }
        const maxVisibleId = this.getMaxVisibleMessageId();
        if (maxVisibleId > this.lastReadId) {
            this.markMessagesRead(maxVisibleId);
        }
    }

    markMessagesRead(lastReadId) {
        const nextId = Number(lastReadId) || 0;
        if (nextId <= this.lastReadId) {
            return;
        }
        this.lastReadId = nextId;
        this.pendingReadId = Math.max(this.pendingReadId, nextId);
        if (this.markReadTimer) {
            clearTimeout(this.markReadTimer);
        }
        this.markReadTimer = setTimeout(() => {
            this.markReadTimer = null;
            const readId = this.pendingReadId;
            fetch(`${window.BACKEND_URL}/api/messages/read?user=${currentUserUUID}`, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ last_read_id: readId }),
            }).catch((error) => {
                console.error('Failed to mark messages read:', error);
            });
        }, 250);
    }

    applyRemoteRead(lastReadId) {
        const nextId = Number(lastReadId) || 0;
        if (nextId > this.lastReadId) {
            this.lastReadId = nextId;
        }
    }

    playMessageSound() {
        this.messageSound.currentTime = 0;
        this.messageSound.play().catch((error) => {
            console.log('Не удалось воспроизвести звук сообщения:', error);
        });
    }

    canManageMessage(messageData, isOwn = null) {
        const ownMessage = isOwn == null
            ? (messageData.isOwn || messageData.user_uuid === this.currentUserUUID)
            : isOwn;
        return ownMessage || !!window.currentUserIsAdmin;
    }

    getMessageText(messageData) {
        const normalized = this.normalizeMessageData(messageData);
        if (normalized.type === 'media' || normalized.message_type === 'media') {
            return '';
        }
        return normalized.content == null ? '' : String(normalized.content);
    }

    getReactionEmojiCacheKey() {
        return `bungaaCordReactionEmojis:${window.BACKEND_URL || ''}`;
    }

    getRecentReactionCacheKey() {
        return `bungaaCordRecentReactions:${window.BACKEND_URL || ''}`;
    }

    getReactionKeywordCacheKey() {
        return `bungaaCordReactionKeywords:${window.BACKEND_URL || ''}`;
    }

    normalizeReactionSearchText(text) {
        return String(text || '').toLowerCase().replace(/ё/g, 'е').trim().replace(/\s+/g, ' ');
    }

    setReactionEmojis(emojis) {
        this.reactionEmojis = emojis;
        this.reactionEmojiSet = new Set(emojis);
    }

    isAllowedReactionEmoji(emoji) {
        return typeof emoji === 'string'
            && emoji.length > 0
            && emoji.length <= 64
            && this.reactionEmojiSet.has(emoji);
    }

    readCachedReactionEmojis() {
        try {
            const raw = localStorage.getItem(this.getReactionEmojiCacheKey());
            if (!raw) {
                return null;
            }

            const parsed = JSON.parse(raw);
            if (
                parsed
                && typeof parsed.version === 'string'
                && parsed.version
                && Array.isArray(parsed.emojis)
                && parsed.emojis.length
                && parsed.emojis.every((emoji) => typeof emoji === 'string' && emoji)
            ) {
                return parsed.emojis;
            }
        } catch (error) {
            console.error('Не удалось прочитать кэш реакций:', error);
        }
        return null;
    }

    saveCachedReactionEmojis(version, emojis) {
        try {
            localStorage.setItem(this.getReactionEmojiCacheKey(), JSON.stringify({
                version,
                emojis,
            }));
        } catch (error) {
            console.error('Не удалось сохранить кэш реакций:', error);
        }
    }

    async ensureReactionEmojis() {
        if (this.reactionEmojis.length) {
            return;
        }
        if (this.reactionEmojisPromise) {
            await this.reactionEmojisPromise;
            return;
        }

        this.reactionEmojisPromise = this.loadReactionEmojis();
        try {
            await this.reactionEmojisPromise;
        } finally {
            this.reactionEmojisPromise = null;
        }
    }

    async loadReactionEmojis() {
        const cachedEmojis = this.readCachedReactionEmojis();
        if (cachedEmojis) {
            this.setReactionEmojis(cachedEmojis);
            return;
        }

        try {
            const response = await fetch(
                `${window.BACKEND_URL}/api/messages/reactions?user=${this.currentUserUUID}`
            );
            const data = await response.json().catch(() => ({}));
            if (
                response.ok
                && typeof data.version === 'string'
                && data.version
                && Array.isArray(data.emojis)
                && data.emojis.length
            ) {
                this.setReactionEmojis(data.emojis.filter((emoji) => typeof emoji === 'string' && emoji));
                this.saveCachedReactionEmojis(data.version, this.reactionEmojis);
                return;
            }
        } catch (error) {
            console.error('Не удалось загрузить список реакций:', error);
        }

        this.setReactionEmojis(['👍', '👎', '❤️', '😂', '😮', '😢', '😡', '🎉', '🔥', '👀']);
    }

    readCachedReactionKeywords() {
        try {
            const raw = localStorage.getItem(this.getReactionKeywordCacheKey());
            if (!raw) {
                return null;
            }

            const parsed = JSON.parse(raw);
            if (
                parsed
                && typeof parsed.version === 'string'
                && parsed.version
                && parsed.keywords
                && typeof parsed.keywords === 'object'
                && !Array.isArray(parsed.keywords)
            ) {
                return parsed.keywords;
            }
        } catch (error) {
            console.error('Не удалось прочитать кэш словаря реакций:', error);
        }
        return null;
    }

    saveCachedReactionKeywords(version, keywords) {
        try {
            localStorage.setItem(this.getReactionKeywordCacheKey(), JSON.stringify({
                version,
                keywords,
            }));
        } catch (error) {
            console.error('Не удалось сохранить кэш словаря реакций:', error);
        }
    }

    setReactionKeywords(keywords) {
        const nextKeywords = {};
        Object.keys(keywords || {}).forEach((emoji) => {
            if (this.isAllowedReactionEmoji(emoji) && typeof keywords[emoji] === 'string') {
                nextKeywords[emoji] = this.normalizeReactionSearchText(keywords[emoji]);
            }
        });
        this.reactionKeywords = nextKeywords;
    }

    async ensureReactionKeywords() {
        if (Object.keys(this.reactionKeywords).length) {
            return;
        }
        if (this.reactionKeywordsPromise) {
            await this.reactionKeywordsPromise;
            return;
        }

        this.reactionKeywordsPromise = this.loadReactionKeywords();
        try {
            await this.reactionKeywordsPromise;
        } finally {
            this.reactionKeywordsPromise = null;
        }
    }

    async loadReactionKeywords() {
        await this.ensureReactionEmojis();

        const cachedKeywords = this.readCachedReactionKeywords();
        if (cachedKeywords) {
            this.setReactionKeywords(cachedKeywords);
            return;
        }

        try {
            const response = await fetch(
                `${window.BACKEND_URL}/api/messages/reactions/keywords?user=${this.currentUserUUID}`
            );
            const data = await response.json().catch(() => ({}));
            if (
                response.ok
                && typeof data.version === 'string'
                && data.version
                && data.keywords
                && typeof data.keywords === 'object'
            ) {
                this.setReactionKeywords(data.keywords);
                this.saveCachedReactionKeywords(data.version, this.reactionKeywords);
            }
        } catch (error) {
            console.error('Не удалось загрузить словарь реакций:', error);
        }
    }

    reactionEmojiMatchesQuery(emoji, query) {
        if (!query) {
            return true;
        }
        if (emoji.includes(query)) {
            return true;
        }

        const haystack = this.reactionKeywords[emoji] || '';
        return query.split(' ').every((token) => haystack.includes(token));
    }

    applyReactionPickerSearch() {
        const query = this.normalizeReactionSearchText(
            this.reactionPickerSearch ? this.reactionPickerSearch.value : ''
        );
        const searching = Boolean(query);

        if (this.recentReactionSection) {
            this.recentReactionSection.hidden = searching || this.readRecentReactionEmojis().length === 0;
        }

        let visibleCount = 0;
        this.reactionPickerButtons.forEach((button) => {
            const emoji = button.textContent;
            const visible = this.isAllowedReactionEmoji(emoji) && this.reactionEmojiMatchesQuery(emoji, query);
            button.hidden = !visible;
            if (visible) {
                visibleCount += 1;
            }
        });

        if (this.reactionPickerEmpty) {
            this.reactionPickerEmpty.hidden = !searching || visibleCount > 0;
        }
    }

    resetReactionPickerSearch() {
        if (this.reactionPickerSearch) {
            this.reactionPickerSearch.value = '';
        }
        this.applyReactionPickerSearch();
        if (this.reactionPickerBody) {
            this.reactionPickerBody.scrollTop = 0;
        }
    }

    readRecentReactionEmojis() {
        try {
            const raw = localStorage.getItem(this.getRecentReactionCacheKey());
            if (!raw) {
                return [];
            }

            const parsed = JSON.parse(raw);
            if (!Array.isArray(parsed)) {
                return [];
            }

            const recent = [];
            const seen = new Set();
            parsed.forEach((emoji) => {
                if (recent.length >= this.recentReactionLimit || seen.has(emoji) || !this.isAllowedReactionEmoji(emoji)) {
                    return;
                }
                seen.add(emoji);
                recent.push(emoji);
            });
            return recent;
        } catch (error) {
            console.error('Не удалось прочитать недавние реакции:', error);
            return [];
        }
    }

    rememberReactionEmoji(emoji) {
        if (!this.isAllowedReactionEmoji(emoji)) {
            return;
        }

        const recent = [
            emoji,
            ...this.readRecentReactionEmojis().filter((item) => item !== emoji),
        ].slice(0, this.recentReactionLimit);

        try {
            localStorage.setItem(this.getRecentReactionCacheKey(), JSON.stringify(recent));
        } catch (error) {
            console.error('Не удалось сохранить недавние реакции:', error);
        }
        this.refreshRecentReactions();
    }

    createReactionPickerButton(emoji) {
        const button = document.createElement('button');
        button.type = 'button';
        button.className = 'chat-reaction-picker-btn';
        button.textContent = emoji;
        button.title = emoji;
        button.addEventListener('click', (event) => {
            event.preventDefault();
            event.stopPropagation();
            if (!this.isAllowedReactionEmoji(emoji) || this.openReactionMessageId == null) {
                this.closeReactionPicker();
                return;
            }
            const messageId = this.openReactionMessageId;
            this.closeReactionPicker();
            this.toggleMessageReaction(messageId, emoji);
        });
        return button;
    }

    refreshRecentReactions() {
        if (!this.recentReactionSection || !this.recentReactionGrid) {
            return;
        }

        const recent = this.readRecentReactionEmojis();
        this.recentReactionGrid.replaceChildren();
        recent.forEach((emoji) => {
            this.recentReactionGrid.appendChild(this.createReactionPickerButton(emoji));
        });
        this.applyReactionPickerSearch();
    }

    async initReactionPicker() {
        if (!this.chatReactionPicker) {
            return;
        }

        await this.ensureReactionEmojis();
        await this.ensureReactionKeywords();
        if (!this.chatReactionPicker.childElementCount) {
            const searchInput = document.createElement('input');
            searchInput.type = 'search';
            searchInput.className = 'chat-reaction-picker-search';
            searchInput.placeholder = 'Поиск';
            searchInput.setAttribute('aria-label', 'Поиск эмодзи');
            searchInput.addEventListener('input', () => this.applyReactionPickerSearch());
            searchInput.addEventListener('click', (event) => event.stopPropagation());
            searchInput.addEventListener('keydown', (event) => {
                if (event.key !== 'Escape') {
                    event.stopPropagation();
                }
            });

            const body = document.createElement('div');
            body.className = 'chat-reaction-picker-body';

            const recentSection = document.createElement('div');
            recentSection.className = 'chat-reaction-picker-section chat-reaction-picker-recent';
            recentSection.hidden = true;

            const recentLabel = document.createElement('div');
            recentLabel.className = 'chat-reaction-picker-label';
            recentLabel.textContent = 'Последние использованные';

            const recentGrid = document.createElement('div');
            recentGrid.className = 'chat-reaction-picker-grid';
            recentSection.append(recentLabel, recentGrid);

            const allSection = document.createElement('div');
            allSection.className = 'chat-reaction-picker-section';

            const allLabel = document.createElement('div');
            allLabel.className = 'chat-reaction-picker-label';
            allLabel.textContent = 'Эмодзи';

            const allGrid = document.createElement('div');
            allGrid.className = 'chat-reaction-picker-grid';
            this.reactionPickerButtons = [];
            this.reactionEmojis.forEach((emoji) => {
                if (this.isAllowedReactionEmoji(emoji)) {
                    const button = this.createReactionPickerButton(emoji);
                    this.reactionPickerButtons.push(button);
                    allGrid.appendChild(button);
                }
            });
            allSection.append(allLabel, allGrid);

            const emptyState = document.createElement('div');
            emptyState.className = 'chat-reaction-picker-empty';
            emptyState.hidden = true;
            emptyState.textContent = 'Ничего не найдено';

            body.append(recentSection, allSection, emptyState);

            this.reactionPickerSearch = searchInput;
            this.reactionPickerBody = body;
            this.reactionPickerEmpty = emptyState;
            this.recentReactionSection = recentSection;
            this.recentReactionGrid = recentGrid;
            this.chatReactionPicker.append(searchInput, body);
        }
        this.refreshRecentReactions();
    }

    createReactionBar(messageData) {
        const bar = document.createElement('div');
        bar.className = 'chat-message-reactions';
        this.fillReactionBar(bar, messageData);
        return bar;
    }

    fillReactionBar(bar, messageData) {
        const reactions = Array.isArray(messageData.reactions) ? messageData.reactions : [];
        bar.replaceChildren();
        bar.classList.toggle('has-reactions', reactions.length > 0);

        reactions.forEach((reaction) => {
            const users = Array.isArray(reaction.users) ? reaction.users : [];
            const reactedByMe = users.some((user) => user && user.uuid === this.currentUserUUID);
            const chip = document.createElement('button');
            chip.type = 'button';
            chip.className = 'chat-message-reaction';
            if (reactedByMe) {
                chip.classList.add('own');
            }
            chip.title = users.map((user) => user.username || 'Unknown').join(', ');

            const emoji = document.createElement('span');
            emoji.textContent = reaction.emoji;
            const count = document.createElement('span');
            count.className = 'chat-message-reaction-count';
            count.textContent = String(reaction.count || users.length || 0);
            chip.appendChild(emoji);
            chip.appendChild(count);
            chip.addEventListener('click', (event) => {
                event.preventDefault();
                event.stopPropagation();
                this.toggleMessageReaction(messageData.id, reaction.emoji);
            });
            bar.appendChild(chip);
        });

        if (messageData.id != null) {
            const addBtn = document.createElement('button');
            addBtn.type = 'button';
            addBtn.className = 'chat-reaction-add';
            addBtn.title = 'Добавить реакцию';
            addBtn.setAttribute('aria-label', 'Добавить реакцию');
            addBtn.innerHTML = `
                <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
                    <circle class="chat-reaction-add-face" cx="12" cy="12" r="9"></circle>
                    <circle class="chat-reaction-add-eye" cx="9" cy="10" r="1.15"></circle>
                    <circle class="chat-reaction-add-eye" cx="15" cy="10" r="1.15"></circle>
                    <path class="chat-reaction-add-smile" d="M8.2 14.1c1.15 1.55 2.45 2.3 3.8 2.3s2.65-.75 3.8-2.3"></path>
                </svg>
                <span class="chat-reaction-add-plus">+</span>
            `;
            addBtn.addEventListener('click', (event) => {
                event.preventDefault();
                event.stopPropagation();
                const rect = addBtn.getBoundingClientRect();
                this.openReactionPicker(messageData.id, rect.left, rect.bottom + 4);
            });
            bar.appendChild(addBtn);
        }
    }

    async openReactionPicker(messageId, clientX, clientY) {
        if (!this.chatReactionPicker || messageId == null) {
            return;
        }

        this.closeMessageMenus();
        await this.initReactionPicker();
        this.resetReactionPickerSearch();
        this.openReactionMessageId = messageId;
        this.chatReactionPicker.hidden = false;
        if (this.reactionPickerSearch) {
            this.reactionPickerSearch.focus();
        }
        this.chatReactionPicker.style.left = `${clientX}px`;
        this.chatReactionPicker.style.top = `${clientY}px`;

        const pickerRect = this.chatReactionPicker.getBoundingClientRect();
        const maxLeft = window.innerWidth - pickerRect.width - 4;
        const openUp = clientY + pickerRect.height > window.innerHeight - 4;
        const nextTop = openUp ? clientY - pickerRect.height - 8 : clientY;
        const maxTop = window.innerHeight - pickerRect.height - 4;
        this.chatReactionPicker.style.left = `${Math.max(4, Math.min(clientX, maxLeft))}px`;
        this.chatReactionPicker.style.top = `${Math.max(4, Math.min(nextTop, maxTop))}px`;
    }

    closeReactionPicker() {
        if (this.chatReactionPicker) {
            this.chatReactionPicker.hidden = true;
            this.chatReactionPicker.style.left = '';
            this.chatReactionPicker.style.top = '';
        }
        this.openReactionMessageId = null;
        this.resetReactionPickerSearch();
    }

    getMessageReactions(messageId) {
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        const reactions = messageElement && messageElement._chatMessage
            ? messageElement._chatMessage.reactions
            : [];
        return Array.isArray(reactions) ? reactions : [];
    }

    userHasReaction(messageId, emoji) {
        return this.getMessageReactions(messageId).some((reaction) => {
            if (!reaction || reaction.emoji !== emoji) {
                return false;
            }
            const users = Array.isArray(reaction.users) ? reaction.users : [];
            return users.some((user) => user && user.uuid === this.currentUserUUID);
        });
    }

    countUserReactions(messageId) {
        return this.getMessageReactions(messageId).filter((reaction) => {
            const users = Array.isArray(reaction && reaction.users) ? reaction.users : [];
            return users.some((user) => user && user.uuid === this.currentUserUUID);
        }).length;
    }

    async toggleMessageReaction(messageId, emoji) {
        if (messageId == null || !emoji) {
            return;
        }

        await this.ensureReactionEmojis();
        const alreadyReacted = this.userHasReaction(messageId, emoji);
        if (!this.isAllowedReactionEmoji(emoji)) {
            const existingReactions = this.getMessageReactions(messageId);
            const alreadyOnMessage = existingReactions.some((reaction) => reaction && reaction.emoji === emoji);
            if (!alreadyOnMessage) {
                return;
            }
        }

        if (!alreadyReacted && this.countUserReactions(messageId) >= this.maxReactionsPerUser) {
            this.showSystemMessage(
                `Можно поставить не больше ${this.maxReactionsPerUser} реакций на одно сообщение`
            );
            return;
        }

        try {
            const response = await fetch(
                `${window.BACKEND_URL}/api/messages/reaction?user=${this.currentUserUUID}&id=${messageId}`,
                {
                    method: 'POST',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ emoji }),
                }
            );
            const data = await response.json().catch(() => ({}));
            if (!response.ok || data.status !== 'ok') {
                this.showSystemMessage(data.error || 'Не удалось поставить реакцию');
                return;
            }
            this.applyMessageReactions(data.message_id, data.reactions);
            this.rememberReactionEmoji(emoji);
        } catch (error) {
            console.error('Ошибка реакции:', error);
            this.showSystemMessage('Не удалось поставить реакцию');
        }
    }

    applyMessageReactions(messageId, reactions) {
        if (messageId == null) {
            return;
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement) {
            return;
        }

        const nextReactions = Array.isArray(reactions) ? reactions : [];
        if (messageElement._chatMessage) {
            messageElement._chatMessage.reactions = nextReactions;
        }

        let bar = messageElement.querySelector('.chat-message-reactions');
        if (!bar) {
            bar = document.createElement('div');
            bar.className = 'chat-message-reactions';
            messageElement.appendChild(bar);
        }

        this.fillReactionBar(bar, {
            ...(messageElement._chatMessage || {}),
            id: messageId,
            reactions: nextReactions,
        });
    }

    createMessageMenu(messageData, isOwn) {
        const menu = document.createElement('div');
        menu.className = 'chat-message-menu';
        menu.hidden = true;

        const reactionBtn = document.createElement('button');
        reactionBtn.type = 'button';
        reactionBtn.className = 'chat-message-menu-item';
        reactionBtn.textContent = 'Реакция';
        reactionBtn.addEventListener('click', (event) => {
            event.preventDefault();
            event.stopPropagation();
            this.openReactionPicker(messageData.id, event.clientX, event.clientY);
        });
        menu.appendChild(reactionBtn);

        const replyBtn = document.createElement('button');
        replyBtn.type = 'button';
        replyBtn.className = 'chat-message-menu-item';
        replyBtn.textContent = 'Ответить';
        replyBtn.addEventListener('click', (event) => {
            event.preventDefault();
            event.stopPropagation();
            this.startMessageReply(messageData.id);
        });
        menu.appendChild(replyBtn);

        const copyBtn = document.createElement('button');
        copyBtn.type = 'button';
        copyBtn.className = 'chat-message-menu-item';
        copyBtn.textContent = 'Скопировать текст';
        copyBtn.addEventListener('click', (event) => {
            event.preventDefault();
            event.stopPropagation();
            this.copyMessageText(messageData.id);
        });
        menu.appendChild(copyBtn);

        if (this.canManageMessage(messageData, isOwn)) {
            const editBtn = document.createElement('button');
            editBtn.type = 'button';
            editBtn.className = 'chat-message-menu-item';
            editBtn.textContent = 'Изменить';
            editBtn.addEventListener('click', (event) => {
                event.preventDefault();
                event.stopPropagation();
                this.startMessageEdit(messageData.id);
            });
            menu.appendChild(editBtn);

            const deleteBtn = document.createElement('button');
            deleteBtn.type = 'button';
            deleteBtn.className = 'chat-message-menu-item danger';
            deleteBtn.textContent = 'Удалить';
            deleteBtn.addEventListener('click', (event) => {
                event.preventDefault();
                event.stopPropagation();
                this.deleteMessage(messageData.id);
            });
            menu.appendChild(deleteBtn);
        }

        return menu;
    }

    openMessageMenu(messageId, clientX, clientY) {
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement) {
            return;
        }

        const menu = messageElement.querySelector('.chat-message-menu');
        this.closeMessageMenus();
        if (!menu) {
            return;
        }

        menu.hidden = false;
        menu.style.left = `${clientX}px`;
        menu.style.top = `${clientY}px`;

        const menuRect = menu.getBoundingClientRect();
        const maxLeft = window.innerWidth - menuRect.width - 4;
        const maxTop = window.innerHeight - menuRect.height - 4;
        menu.style.left = `${Math.max(4, Math.min(clientX, maxLeft))}px`;
        menu.style.top = `${Math.max(4, Math.min(clientY, maxTop))}px`;
        this.openMenuMessageId = messageId;
    }

    closeMessageMenus() {
        this.chatMessages.querySelectorAll('.chat-message-menu').forEach((menu) => {
            menu.hidden = true;
            menu.style.left = '';
            menu.style.top = '';
        });
        this.openMenuMessageId = null;
    }

    async copyMessageText(messageId) {
        this.closeMessageMenus();
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        const text = messageElement ? this.getMessageText(messageElement._chatMessage || {}) : '';
        if (!text) {
            this.showSystemMessage('В этом сообщении нет текста');
            return;
        }

        try {
            await navigator.clipboard.writeText(text);
        } catch (error) {
            const helper = document.createElement('textarea');
            helper.value = text;
            document.body.appendChild(helper);
            helper.select();
            document.execCommand('copy');
            helper.remove();
        }
    }

    getEditPreviewText(messageData) {
        const text = this.getMessageText(messageData).replace(/\s+/g, ' ').trim();
        if (text) {
            return text.length > 80 ? `${text.slice(0, 80)}…` : text;
        }
        return 'сообщение с вложением';
    }

    createReplyQuote(reply) {
        if (!reply || reply.id == null) {
            return null;
        }

        const quote = document.createElement('button');
        quote.type = 'button';
        quote.className = 'chat-message-reply';
        quote.dataset.replyTo = String(reply.id);

        if (reply.deleted) {
            this.fillDeletedReplyQuote(quote);
            return quote;
        }

        const author = document.createElement('span');
        author.className = 'chat-message-reply-author';
        author.textContent = reply.username || 'Unknown';

        const preview = document.createElement('span');
        preview.className = 'chat-message-reply-text';
        const previewText = String(reply.content || '').replace(/\s+/g, ' ').trim();
        preview.textContent = previewText || 'сообщение с вложением';

        quote.appendChild(author);
        quote.appendChild(preview);
        quote.addEventListener('click', (event) => {
            event.preventDefault();
            event.stopPropagation();
            this.scrollToRepliedMessage(reply.id);
        });
        return quote;
    }

    scrollToRepliedMessage(messageId) {
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement) {
            return;
        }
        this.stickChatToBottom = false;
        messageElement.scrollIntoView({ block: 'nearest', behavior: 'smooth' });
        messageElement.classList.add('reply-target');
        window.setTimeout(() => {
            this.syncChatStickToBottom();
            messageElement.classList.remove('reply-target');
        }, 1200);
    }

    fillDeletedReplyQuote(quote) {
        quote.classList.add('deleted');
        quote.disabled = true;
        quote.replaceChildren();

        const author = document.createElement('span');
        author.className = 'chat-message-reply-author';
        author.textContent = 'Unknown user';

        const preview = document.createElement('span');
        preview.className = 'chat-message-reply-text';
        preview.textContent = 'Deleted message';

        quote.appendChild(author);
        quote.appendChild(preview);
    }

    markRepliesAsDeleted(messageId) {
        this.chatMessages.querySelectorAll(`.chat-message-reply[data-reply-to="${String(messageId)}"]`).forEach((quote) => {
            this.fillDeletedReplyQuote(quote);
        });
    }

    updateReplyQuotes(messageData) {
        if (!messageData || messageData.id == null) {
            return;
        }
        const previewText = this.getEditPreviewText(messageData);
        const username = messageData.username || 'Unknown';
        this.chatMessages.querySelectorAll(`.chat-message-reply[data-reply-to="${String(messageData.id)}"]`).forEach((quote) => {
            if (quote.classList.contains('deleted')) {
                return;
            }
            const author = quote.querySelector('.chat-message-reply-author');
            const preview = quote.querySelector('.chat-message-reply-text');
            if (author) {
                author.textContent = username;
            }
            if (preview) {
                preview.textContent = previewText;
            }
        });
    }

    setReplyModeUi(isReplying) {
        if (this.chatReplyBanner) {
            this.chatReplyBanner.hidden = !isReplying;
        }
        if (!this.editingMessageId) {
            this.chatInput.placeholder = isReplying
                ? 'Напишите ответ...'
                : this.defaultInputPlaceholder;
        }
    }

    startMessageReply(messageId) {
        this.closeMessageMenus();
        if (this.editingMessageId != null) {
            this.cancelMessageEdit();
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement) {
            return;
        }

        const messageData = messageElement._chatMessage || {};
        this.replyingToMessageId = messageId;
        if (this.chatReplyBannerPreview) {
            const username = messageData.username ? `${messageData.username}: ` : '';
            this.chatReplyBannerPreview.textContent = `${username}${this.getEditPreviewText(messageData)}`;
        }
        this.setReplyModeUi(true);
        this.chatInput.focus();
    }

    cancelMessageReply() {
        if (this.replyingToMessageId == null) {
            return;
        }
        this.finishMessageReply();
        this.chatInput.focus();
    }

    finishMessageReply() {
        this.replyingToMessageId = null;
        this.setReplyModeUi(false);
    }

    highlightEditedMessage(messageId) {
        this.chatMessages.querySelectorAll('.chat-message-block.editing').forEach((element) => {
            element.classList.remove('editing');
        });
        if (messageId == null) {
            return;
        }
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (messageElement) {
            messageElement.classList.add('editing');
            this.stickChatToBottom = false;
            messageElement.scrollIntoView({ block: 'nearest' });
            this.syncChatStickToBottom();
        }
    }

    resizeChatInput() {
        if (!this.chatInput) {
            return;
        }

        const styles = window.getComputedStyle(this.chatInput);
        const lineHeight = parseFloat(styles.lineHeight) || 20;
        const padding = (parseFloat(styles.paddingTop) || 0) + (parseFloat(styles.paddingBottom) || 0);
        const minHeight = lineHeight + padding;
        const maxHeight = (lineHeight * 3) + padding;

        this.chatInput.style.height = `${minHeight}px`;
        const contentHeight = this.chatInput.value ? this.chatInput.scrollHeight : minHeight;
        const nextHeight = Math.min(Math.max(contentHeight, minHeight), maxHeight);
        this.chatInput.style.height = `${nextHeight}px`;
        this.chatInput.style.overflowY = contentHeight > maxHeight + 1 ? 'auto' : 'hidden';
    }

    setEditModeUi(isEditing) {
        if (this.chatEditBanner) {
            this.chatEditBanner.hidden = !isEditing;
        }
        this.chatInput.placeholder = isEditing
            ? 'Измените сообщение...'
            : this.defaultInputPlaceholder;
        this.sendMessageBtn.title = isEditing ? 'Сохранить' : 'Отправить';
        this.sendMessageBtn.setAttribute('aria-label', isEditing ? 'Сохранить' : 'Отправить');
    }

    startMessageEdit(messageId) {
        this.closeMessageMenus();
        if (this.replyingToMessageId != null) {
            this.finishMessageReply();
        }
        if (this.editingMessageId != null) {
            this.cancelMessageEdit();
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement || !this.canManageMessage(messageElement._chatMessage || {})) {
            return;
        }

        const messageData = messageElement._chatMessage || {};
        this.editDraftText = this.chatInput.value;
        this.editDraftAttachments = this.pendingAttachments;
        this.pendingAttachments = this.getMessageAttachments(messageData)
            .filter((attachment) => attachment && attachment.url)
            .map((attachment) => this.createExistingPendingAttachment(attachment));
        this.renderPendingAttachments();

        this.editingMessageId = messageId;
        this.chatInput.value = this.getMessageText(messageData);
        this.resizeChatInput();
        if (this.chatEditBannerPreview) {
            const username = messageData.username ? `${messageData.username}: ` : '';
            this.chatEditBannerPreview.textContent = `${username}${this.getEditPreviewText(messageData)}`;
        }
        this.setEditModeUi(true);
        this.highlightEditedMessage(messageId);
        this.chatInput.focus();
        this.chatInput.setSelectionRange(this.chatInput.value.length, this.chatInput.value.length);
    }

    cancelMessageEdit() {
        if (this.editingMessageId == null) {
            return;
        }
        this.finishMessageEdit();
    }

    finishMessageEdit() {
        this.editingMessageId = null;
        this.highlightEditedMessage(null);
        this.setEditModeUi(false);
        this.chatInput.value = this.editDraftText;
        this.resizeChatInput();
        this.pendingAttachments.forEach((attachment) => this.revokeAttachmentPreview(attachment));
        this.pendingAttachments = this.editDraftAttachments;
        this.editDraftText = '';
        this.editDraftAttachments = [];
        this.renderPendingAttachments();
        this.chatInput.focus();
    }

    async saveMessageEdit(messageId, rawText) {
        const newText = String(rawText || '').trim();
        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!newText && this.pendingAttachments.length === 0) {
            this.showSystemMessage('Текст сообщения не может быть пустым');
            return;
        }

        if (this.isSending) {
            return;
        }

        this.isSending = true;
        this.sendMessageBtn.disabled = true;

        try {
            const attachments = await this.collectEditAttachments();
            const response = await fetch(
                `${window.BACKEND_URL}/api/messages?user=${this.currentUserUUID}&id=${messageId}`,
                {
                    method: 'PUT',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ content: newText, attachments }),
                }
            );
            const data = await response.json().catch(() => ({}));
            if (!response.ok || data.status !== 'ok') {
                this.showSystemMessage(data.error || 'Не удалось изменить сообщение');
                return;
            }

            this.applyEditedMessage(data.message);
            this.finishMessageEdit();
        } catch (error) {
            console.error('Ошибка изменения сообщения:', error);
            this.showSystemMessage('Не удалось изменить сообщение');
        } finally {
            this.isSending = false;
            this.sendMessageBtn.disabled = false;
        }
    }

    applyEditedMessage(messageData) {
        if (!messageData || messageData.id == null) {
            return;
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageData.id)}"]`
        );
        if (!messageElement) {
            return;
        }

        const normalized = this.normalizeMessageData({
            ...messageData,
            isOwn: messageData.user_uuid === this.currentUserUUID,
        });
        const replacement = this.createMessageElement(normalized);
        messageElement.replaceWith(replacement);
        this.updateReplyQuotes(normalized);
        if (String(this.editingMessageId) === String(messageData.id)) {
            this.highlightEditedMessage(messageData.id);
        }
    }

    async deleteMessage(messageId) {
        this.closeMessageMenus();
        if (messageId == null) {
            return;
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (!messageElement || !this.canManageMessage(messageElement._chatMessage || {})) {
            return;
        }

        const confirmed = confirm('Удалить это сообщение?');
        if (!confirmed) {
            return;
        }

        try {
            const response = await fetch(
                `${window.BACKEND_URL}/api/messages?user=${this.currentUserUUID}&id=${messageId}`,
                { method: 'DELETE' }
            );
            const data = await response.json().catch(() => ({}));

            if (!response.ok || data.status !== 'ok') {
                this.showSystemMessage(data.error || 'Не удалось удалить сообщение');
                return;
            }

            this.removeMessage(messageId);
        } catch (error) {
            console.error('Ошибка удаления сообщения:', error);
            this.showSystemMessage('Не удалось удалить сообщение');
        }
    }

    removeMessage(messageId) {
        if (messageId == null) {
            return;
        }

        const messageElement = this.chatMessages.querySelector(
            `[data-message-id="${String(messageId)}"]`
        );
        if (messageElement) {
            messageElement.remove();
        }
        this.markRepliesAsDeleted(messageId);
        if (String(this.editingMessageId) === String(messageId)) {
            this.cancelMessageEdit();
        }
        if (String(this.replyingToMessageId) === String(messageId)) {
            this.cancelMessageReply();
        }
    }
    
    // Метод для очистки ресурсов
    destroy() {
        // Удаляем обработчик вставки с конкретных элементов
        if (this.pasteHandler) {
            this.chatInput.removeEventListener('paste', this.pasteHandler);
            console.log('✓ Обработчик вставки удален');
        }
        this.clearPendingAttachments();
    }
}

// Инициализация чата после загрузки данных пользователя
function initializeChat() {
    // Проверяем, не был ли ChatManager уже инициализирован
    if (window.chatManager && window.chatManager instanceof ChatManager) {
        return;
    }
    
    console.log('Инициализация ChatManager...');
    
    // Создаем chatManager с данными пользователя
    window.chatManager = new ChatManager();
    console.log('✓ ChatManager создан');
    
    // Ждем пока WebSocket подключится
    const waitForWebSocket = setInterval(() => {
        if (window.ws) {
            console.log('   WebSocket состояние:', window.ws.readyState);
            
            if (window.ws.readyState === WebSocket.OPEN) {
                window.chatManager.setWebSocket(window.ws);
                console.log('✓ Чат инициализирован с WebSocket соединением');
                clearInterval(waitForWebSocket);
            }
        } else {
            console.log('   WebSocket еще не создан...');
        }
    }, 100);
}

// Экспорт для использования в других скриптах
window.ChatManager = ChatManager;