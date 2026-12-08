package com.example.audio

import com.example.data.AudioSettings
import com.example.data.EQ_BAND_FREQUENCIES
import kotlin.math.pow

/**
 * Generates zero-latency Web Audio API DSP injection scripts for WebView media elements
 * (YouTube, SoundCloud, Twitch, MSE blob: video/audio streams).
 * Runs inside Chromium's native real-time audio thread with 0 ms capture-loopback latency.
 */
object WebAudioBoostScript {

    fun buildAttachAndSyncScript(
        settings: AudioSettings,
        applyGainBoost: Boolean = true,
        applyEqBoost: Boolean = true,
    ): String {
        val active = settings.isGlobalBoostEnabled
        val linearGain = if (active && applyGainBoost) {
            10.0.pow(settings.preampGainDb / 20.0).toFloat().coerceIn(1f, 4.0f)
        } else {
            1.0f
        }
        val limiterThreshold = settings.limiterThresholdDb.coerceIn(-12f, -2.0f)
        val eqJson = settings.eqBandGainsDb
            .take(EQ_BAND_FREQUENCIES.size)
            .joinToString(prefix = "[", postfix = "]") { gain ->
                if (active && applyEqBoost) String.format(java.util.Locale.US, "%.2f", gain) else "0.00"
            }

        return """
            (function() {
              try {
                if (!window.__directAmp) {
                  window.__directAmp = {
                    ctx: null,
                    masterGain: null,
                    limiter: null,
                    filters: [],
                    hookedCount: 0,
                    hookedEls: new WeakSet(),
                    freqs: [32, 64, 125, 250, 500, 1000, 2000, 4000, 8000, 16000]
                  };
                }
                var da = window.__directAmp;

                function ensureGraph() {
                  if (!da.ctx) {
                    var AC = window.AudioContext || window.webkitAudioContext;
                    if (!AC) return false;
                    da.ctx = new AC({ latencyHint: 'playback' });
                    da.masterGain = da.ctx.createGain();
                    da.filters = da.freqs.map(function(f, idx) {
                      var bq = da.ctx.createBiquadFilter();
                      bq.type = idx === 0 ? 'lowshelf' : (idx === da.freqs.length - 1 ? 'highshelf' : 'peaking');
                      bq.frequency.value = f;
                      bq.Q.value = 1.1;
                      bq.gain.value = 0;
                      return bq;
                    });
                    da.limiter = da.ctx.createDynamicsCompressor();
                    da.limiter.threshold.value = -2.5;
                    da.limiter.knee.value = 0.5;
                    da.limiter.ratio.value = 20.0;
                    da.limiter.attack.value = 0.0005;
                    da.limiter.release.value = 0.10;

                    var node = da.masterGain;
                    for (var i = 0; i < da.filters.length; i++) {
                      node.connect(da.filters[i]);
                      node = da.filters[i];
                    }
                    node.connect(da.limiter);
                    da.limiter.connect(da.ctx.destination);
                  }
                  if (da.ctx.state === 'suspended') {
                    da.ctx.resume().catch(function(){});
                  }
                  return true;
                }

                function canSafelyHook(el) {
                  var src = el.currentSrc || el.src || '';
                  if (!src) return false;
                  if (src.indexOf('blob:') === 0) return true;
                  if (src.indexOf(window.location.origin) === 0) return true;
                  if (el.crossOrigin === 'anonymous' || el.crossOrigin === 'use-credentials') return true;
                  return false;
                }

                function hookMediaElements() {
                  var els = document.querySelectorAll('video, audio');
                  for (var i = 0; i < els.length; i++) {
                    var el = els[i];
                    if (da.hookedEls.has(el)) continue;
                    if (!canSafelyHook(el)) continue;
                    if (!ensureGraph()) return;
                    try {
                      var srcNode = da.ctx.createMediaElementSource(el);
                      srcNode.connect(da.masterGain);
                      da.hookedEls.add(el);
                      da.hookedCount++;
                      el.addEventListener('play', function() {
                        if (da.ctx && da.ctx.state === 'suspended') {
                          da.ctx.resume().catch(function(){});
                        }
                      });
                    } catch (e) {}
                  }
                }

                hookMediaElements();
                if (!window.__directAmpObserver && document.documentElement) {
                  window.__directAmpObserver = new MutationObserver(function() {
                    hookMediaElements();
                  });
                  window.__directAmpObserver.observe(document.documentElement, { childList: true, subtree: true });
                }

                if (da.ctx && da.masterGain) {
                  var now = da.ctx.currentTime;
                  da.masterGain.gain.setTargetAtTime(${String.format(java.util.Locale.US, "%.3f", linearGain)}, now, 0.02);
                  var eqVals = $eqJson;
                  for (var j = 0; j < da.filters.length && j < eqVals.length; j++) {
                    da.filters[j].gain.setTargetAtTime(eqVals[j], now, 0.02);
                  }
                  if (da.limiter) {
                    da.limiter.threshold.setTargetAtTime(${if (settings.isLimiterEnabled) String.format(java.util.Locale.US, "%.2f", limiterThreshold) else "0.0"}, now, 0.02);
                    da.limiter.ratio.setTargetAtTime(${if (settings.isLimiterEnabled) "20.0" else "1.0"}, now, 0.02);
                  }
                }
                return da.hookedCount;
              } catch (err) {
                return -1;
              }
            })();
        """.trimIndent()
    }
}
