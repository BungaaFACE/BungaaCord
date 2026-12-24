const MOBILE_LAYOUT_QUERY = '(max-width: 768px)';

function isMobileLayout() {
    return window.matchMedia(MOBILE_LAYOUT_QUERY).matches;
}

function syncAppHeight() {
    const viewport = window.visualViewport;
    const height = viewport ? viewport.height : window.innerHeight;
    document.documentElement.style.setProperty('--app-height', `${Math.round(height)}px`);
}

function setSidebarOpen(open) {
    const sidebar = document.getElementById('sidebar');
    const backdrop = document.getElementById('sidebarBackdrop');
    const menuBtn = document.getElementById('mobileMenuBtn');
    if (!sidebar || !backdrop || !menuBtn) {
        return;
    }

    const shouldOpen = Boolean(open) && isMobileLayout();
    document.body.classList.toggle('sidebar-open', shouldOpen);
    sidebar.classList.toggle('open', shouldOpen);
    backdrop.hidden = !shouldOpen;
    menuBtn.setAttribute('aria-expanded', shouldOpen ? 'true' : 'false');
}

function closeSidebar() {
    setSidebarOpen(false);
}

function updateMobileHeader() {
    const channelLabel = document.getElementById('mobileHeaderChannel');
    if (!channelLabel) {
        return;
    }
    channelLabel.textContent = currentRoom ? currentRoom : 'Чат';
}

function syncMobileVoiceButtons() {
    const pairs = [
        ['voiceScreenBtn', 'mobileVoiceScreenBtn'],
        ['voiceMicBtn', 'mobileVoiceMicBtn'],
        ['voiceDeafenBtn', 'mobileVoiceDeafenBtn'],
        ['voiceLeaveBtn', 'mobileVoiceLeaveBtn'],
    ];

    pairs.forEach(([sourceId, targetId]) => {
        const source = document.getElementById(sourceId);
        const target = document.getElementById(targetId);
        if (!source || !target) {
            return;
        }
        target.className = source.className;
        target.title = source.title;
        const sourceIcon = source.querySelector('.btn-icon');
        const targetIcon = target.querySelector('.btn-icon');
        if (sourceIcon && targetIcon) {
            targetIcon.textContent = sourceIcon.textContent;
        }
    });
}

function renderMobileVoiceMembers() {
    const list = document.getElementById('mobileVoiceMembers');
    const nameEl = document.getElementById('mobileVoiceChannelName');
    if (!list) {
        return;
    }

    list.innerHTML = '';
    if (nameEl) {
        nameEl.textContent = currentRoom || 'Голосовой канал';
    }

    if (!currentRoom || !connectedVoiceUsers[currentRoom]) {
        return;
    }

    Object.keys(connectedVoiceUsers[currentRoom]).forEach((username) => {
        const userData = connectedVoiceUsers[currentRoom][username];
        const memberElement = createMemberElement({
            username: username,
            user_uuid: userData.user_uuid,
            isCurrentUser: userData.user_uuid === currentUserUUID,
        });
        list.appendChild(memberElement);
        updateUserMicIndicator(userData.user_uuid, userData.is_mic_muted);
        updateUserSoundIndicator(userData.user_uuid, userData.is_deafened);
        updateUserLiveStatus(userData.user_uuid, userData.is_streaming);
    });
}

function updateMobileVoiceBar() {
    const bar = document.getElementById('mobileVoiceBar');
    const panel = document.getElementById('voiceControlPanel');
    if (!bar) {
        return;
    }

    const inVoice = Boolean(currentRoom) && panel && panel.style.display !== 'none';
    bar.hidden = !inVoice;
    syncMobileVoiceButtons();
    if (inVoice) {
        renderMobileVoiceMembers();
    }
}

function updateMobileChrome() {
    updateMobileHeader();
    updateMobileVoiceBar();
    if (!isMobileLayout()) {
        closeSidebar();
    }
}

function bindMobileVoiceProxy(mobileId, desktopId) {
    const mobileBtn = document.getElementById(mobileId);
    const desktopBtn = document.getElementById(desktopId);
    if (!mobileBtn || !desktopBtn) {
        return;
    }
    mobileBtn.addEventListener('click', () => {
        desktopBtn.click();
        syncMobileVoiceButtons();
        mobileBtn.blur();
    });
}

function initializeMobileLayout() {
    const menuBtn = document.getElementById('mobileMenuBtn');
    const closeBtn = document.getElementById('sidebarCloseBtn');
    const backdrop = document.getElementById('sidebarBackdrop');
    const channelsList = document.getElementById('channelsList');

    syncAppHeight();
    updateMobileChrome();

    if (menuBtn) {
        menuBtn.addEventListener('click', () => {
            setSidebarOpen(!document.body.classList.contains('sidebar-open'));
        });
    }
    if (closeBtn) {
        closeBtn.addEventListener('click', closeSidebar);
    }
    if (backdrop) {
        backdrop.addEventListener('click', closeSidebar);
    }
    if (channelsList) {
        channelsList.addEventListener('click', (event) => {
            if (event.target.closest('.channel-item') && isMobileLayout()) {
                closeSidebar();
            }
        });
    }

    bindMobileVoiceProxy('mobileVoiceScreenBtn', 'voiceScreenBtn');
    bindMobileVoiceProxy('mobileVoiceMicBtn', 'voiceMicBtn');
    bindMobileVoiceProxy('mobileVoiceDeafenBtn', 'voiceDeafenBtn');
    bindMobileVoiceProxy('mobileVoiceLeaveBtn', 'voiceLeaveBtn');

    document.addEventListener('keydown', (event) => {
        if (event.key === 'Escape') {
            closeSidebar();
        }
    });

    window.addEventListener('resize', () => {
        syncAppHeight();
        updateMobileChrome();
    });

    if (window.visualViewport) {
        window.visualViewport.addEventListener('resize', syncAppHeight);
        window.visualViewport.addEventListener('scroll', syncAppHeight);
    }

    const originalShow = window.showVoiceControlPanel;
    const originalHide = window.hideVoiceControlPanel;
    const originalUpdateButtons = window.updateVoicePanelButtons;

    if (typeof originalShow === 'function') {
        window.showVoiceControlPanel = function patchedShowVoiceControlPanel() {
            originalShow();
            updateMobileChrome();
        };
    }
    if (typeof originalHide === 'function') {
        window.hideVoiceControlPanel = function patchedHideVoiceControlPanel() {
            originalHide();
            updateMobileChrome();
        };
    }
    if (typeof originalUpdateButtons === 'function') {
        window.updateVoicePanelButtons = function patchedUpdateVoicePanelButtons() {
            originalUpdateButtons();
            syncMobileVoiceButtons();
        };
    }
}

document.addEventListener('DOMContentLoaded', initializeMobileLayout);
