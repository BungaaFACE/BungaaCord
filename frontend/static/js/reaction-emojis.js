(function (root) {
    const FALLBACK_REACTION_EMOJIS = ['👍', '👎', '❤️', '😂', '😮', '😢', '😡', '🎉', '🔥', '👀'];
    const SKIN_TONE_PATTERN = /[\u{1F3FB}-\u{1F3FF}]/u;
    const EMOJI_RANGES = [
        [0x00A9, 0x00AE],
        [0x203C, 0x203C],
        [0x2049, 0x2049],
        [0x2122, 0x2122],
        [0x2139, 0x2139],
        [0x2194, 0x21AA],
        [0x231A, 0x231B],
        [0x2328, 0x2328],
        [0x23CF, 0x23FA],
        [0x24C2, 0x24C2],
        [0x25AA, 0x25FE],
        [0x2600, 0x27BF],
        [0x2934, 0x2935],
        [0x2B05, 0x2B55],
        [0x3030, 0x303D],
        [0x3297, 0x3299],
        [0x1F000, 0x1FAFF],
    ];

    let cachedReactionEmojis = null;
    let rgiEmojiPattern = null;
    let extendedPictographicPattern = null;
    let emojiModifierBasePattern = null;

    function compileUnicodePatterns() {
        if (rgiEmojiPattern) {
            return true;
        }
        try {
            rgiEmojiPattern = new RegExp('^\\p{RGI_Emoji}$', 'v');
            extendedPictographicPattern = new RegExp('\\p{Extended_Pictographic}', 'u');
            emojiModifierBasePattern = new RegExp('\\p{Emoji_Modifier_Base}', 'u');
            return true;
        } catch (error) {
            return false;
        }
    }

    function isAllowedReactionEmoji(emoji) {
        return typeof emoji === 'string'
            && emoji.length > 0
            && rgiEmojiPattern.test(emoji)
            && !SKIN_TONE_PATTERN.test(emoji);
    }

    function addAllowedEmoji(emoji, seen, bucket) {
        if (seen.has(emoji) || !isAllowedReactionEmoji(emoji)) {
            return false;
        }
        seen.add(emoji);
        if (bucket) {
            bucket.push(emoji);
        }
        return true;
    }

    function splitZwj(emoji) {
        return emoji.split('\u200D');
    }

    function isSeedZwjLeft(emoji) {
        const codePoint = emoji.codePointAt(0);
        return emojiModifierBasePattern.test(emoji)
            || emoji.includes('\uFE0F')
            || (codePoint >= 0x1F344 && codePoint <= 0x1F34F)
            || (codePoint >= 0x1F400 && codePoint <= 0x1F43F)
            || (codePoint >= 0x1F600 && codePoint <= 0x1F64F)
            || (codePoint >= 0x1F9DE && codePoint <= 0x1F9DF)
            || codePoint === 0x1F3F3
            || codePoint === 0x1F3F4;
    }

    function buildReactionEmojis() {
        if (!compileUnicodePatterns()) {
            return FALLBACK_REACTION_EMOJIS.slice();
        }

        const seen = new Set();
        const singles = [];

        EMOJI_RANGES.forEach(([start, end]) => {
            for (let codePoint = start; codePoint <= end; codePoint += 1) {
                const base = String.fromCodePoint(codePoint);
                addAllowedEmoji(base, seen, singles);
                addAllowedEmoji(base + '\uFE0F', seen, singles);
            }
        });

        ['#', '*', '0', '1', '2', '3', '4', '5', '6', '7', '8', '9'].forEach((char) => {
            addAllowedEmoji(char + '\uFE0F\u20E3', seen, singles);
        });

        for (let first = 0x1F1E6; first <= 0x1F1FF; first += 1) {
            for (let second = 0x1F1E6; second <= 0x1F1FF; second += 1) {
                addAllowedEmoji(String.fromCodePoint(first, second), seen, singles);
            }
        }

        const zwjParts = singles.filter((emoji) => extendedPictographicPattern.test(emoji));
        const seedLefts = zwjParts.filter(isSeedZwjLeft);
        let zwjRights = zwjParts.filter((right) => seedLefts.some((left) => (
            isAllowedReactionEmoji(left + '\u200D' + right)
        )));
        let zwjLefts = zwjParts.filter((left) => zwjRights.some((right) => (
            isAllowedReactionEmoji(left + '\u200D' + right)
        )));
        zwjRights = zwjParts.filter((right) => zwjLefts.some((left) => (
            isAllowedReactionEmoji(left + '\u200D' + right)
        )));

        const zwjPairs = [];
        zwjLefts.forEach((left) => {
            zwjRights.forEach((right) => {
                addAllowedEmoji(left + '\u200D' + right, seen, zwjPairs);
            });
        });

        const heads = [...new Set(zwjPairs.map((emoji) => splitZwj(emoji)[0]))];
        const tails = [...new Set(zwjPairs.map((emoji) => splitZwj(emoji).at(-1)))];
        const ends = [...new Set(heads.concat(tails))];
        const people = ends.filter((emoji) => emojiModifierBasePattern.test(emoji));
        const probes = ['👨', '👩', '🧑'].filter((emoji) => zwjParts.includes(emoji));
        const middleSet = new Set(ends);

        zwjParts.forEach((middle) => {
            if (middleSet.has(middle)) {
                return;
            }
            const found = probes.some((left) => probes.some((right) => (
                isAllowedReactionEmoji(left + '\u200D' + middle + '\u200D' + right)
            )));
            if (found) {
                middleSet.add(middle);
            }
        });

        const middles = [...middleSet];
        const zwjTriples = [];
        heads.forEach((left) => {
            middles.forEach((middle) => {
                ends.forEach((right) => {
                    addAllowedEmoji(left + '\u200D' + middle + '\u200D' + right, seen, zwjTriples);
                });
            });
        });

        zwjTriples.forEach((sequence) => {
            people.forEach((person) => {
                addAllowedEmoji(sequence + '\u200D' + person, seen, null);
            });
        });

        const heartJoiners = heads.filter((emoji) => emoji === '❤️' || emoji === '❤');
        const kissMiddles = [];
        if (heartJoiners[0]) {
            zwjParts.forEach((middle) => {
                const found = probes.some((left) => probes.some((right) => (
                    isAllowedReactionEmoji(left + '\u200D' + heartJoiners[0] + '\u200D' + middle + '\u200D' + right)
                )));
                if (found) {
                    kissMiddles.push(middle);
                }
            });
        }

        people.forEach((left) => {
            heartJoiners.forEach((heart) => {
                kissMiddles.forEach((middle) => {
                    people.forEach((right) => {
                        addAllowedEmoji(left + '\u200D' + heart + '\u200D' + middle + '\u200D' + right, seen, null);
                    });
                });
            });
        });

        return [...seen].sort((left, right) => {
            const rankDiff = reactionEmojiRank(left) - reactionEmojiRank(right);
            if (rankDiff !== 0) {
                return rankDiff;
            }
            return left.codePointAt(0) - right.codePointAt(0);
        });
    }

    function reactionEmojiRank(emoji) {
        const codePoint = emoji.codePointAt(0);
        if (codePoint >= 0x1F600 && codePoint <= 0x1F64F) return 0;
        if (codePoint >= 0x1F910 && codePoint <= 0x1F92F) return 1;
        if (codePoint >= 0x1F970 && codePoint <= 0x1F97A) return 2;
        if (codePoint >= 0x1F440 && codePoint <= 0x1F450) return 3;
        if (codePoint >= 0x1F466 && codePoint <= 0x1F9DF) return 4;
        if (codePoint >= 0x1F400 && codePoint <= 0x1F43F) return 5;
        if (codePoint >= 0x1F980 && codePoint <= 0x1F9AE) return 6;
        if (codePoint >= 0x1F330 && codePoint <= 0x1F37F) return 7;
        if (codePoint >= 0x1F3A0 && codePoint <= 0x1F3FA) return 8;
        if (codePoint >= 0x1F680 && codePoint <= 0x1F6FF) return 9;
        if (codePoint >= 0x1F1E6 && codePoint <= 0x1F1FF) return 11;
        return 10;
    }

    root.isAllowedChatReactionEmoji = function (emoji) {
        if (!compileUnicodePatterns()) {
            return FALLBACK_REACTION_EMOJIS.includes(emoji);
        }
        return isAllowedReactionEmoji(emoji);
    };

    root.getChatReactionEmojis = function () {
        if (!cachedReactionEmojis) {
            cachedReactionEmojis = buildReactionEmojis();
            root.CHAT_REACTION_EMOJIS = cachedReactionEmojis;
        }
        return cachedReactionEmojis;
    };
})(typeof globalThis !== 'undefined' ? globalThis : this);
