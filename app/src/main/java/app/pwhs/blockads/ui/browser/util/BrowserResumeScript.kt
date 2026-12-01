package app.pwhs.blockads.ui.browser.util

/** Re-wakes a playing video after the screen comes back (YouTube pauses its UI while hidden). */
internal val RESUME_VIDEO_SCRIPT = """
                    (function() {
                        var vids = document.querySelectorAll('video');
                        for (var i = 0; i < vids.length; i++) {
                            var v = vids[i];
                            if (!v.paused) {
                                v.style.top = '0px';
                                v.dispatchEvent(new Event('canplay'));
                                v.dispatchEvent(new Event('playing'));
                                v.dispatchEvent(new Event('timeupdate'));
                                try { v.play().catch(function(){}); } catch(e) {}
                            }
                        }
                        var mp = document.querySelector('#movie_player');
                        if (mp) {
                            if (typeof mp.updateLastActiveTime === 'function') {
                                try { mp.updateLastActiveTime(); } catch(e) {}
                            }
                            var anyPlaying = false;
                            for (var j = 0; j < vids.length; j++) {
                                if (!vids[j].paused) { anyPlaying = true; break; }
                            }
                            if (anyPlaying) {
                                mp.classList.remove('paused-mode');
                                mp.classList.add('playing-mode');
                                mp.classList.add('ytp-autohide-active');
                                if (typeof mp.playVideo === 'function') {
                                    try { mp.playVideo(); } catch(e) {}
                                }
                                var overlay = document.querySelector('#player-control-overlay');
                                if (overlay) {
                                    overlay.classList.remove('fadein');
                                    overlay.classList.add('fadeout');
                                }
                            }
                        }
                        var dialogs = document.querySelectorAll('dialog, ytm-dialog-renderer, ytm-you-there-renderer, #dialog-container dialog');
                        for (var k = 0; k < dialogs.length; k++) {
                            var d = dialogs[k];
                            var txt = (d.textContent || '').toLowerCase();
                            if (txt.includes('video paused') || txt.includes('continue watching') ||
                                txt.includes('tạm dừng') || txt.includes('tiếp tục xem') ||
                                d.querySelector('.confirm-dialog-content')) {
                                var btn = d.querySelector('button');
                                if (btn) btn.click();
                                if (typeof d.close === 'function') {
                                    try { d.close(); } catch(e) {}
                                }
                            }
                        }
                        window.dispatchEvent(new Event('resize'));
                    })();
""".trimIndent()
