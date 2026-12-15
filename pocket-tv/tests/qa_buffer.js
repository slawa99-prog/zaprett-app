
// In the buffer comparison job only, stop the real decoder at the same
// playback position for both versions. Model the YouTube BUFFERING event.
;(function() {
    var injected = false, buffering = false;
    readMedia = function() {
        sv.pos = v.currentTime;
        if (!injected && sv.pos >= 2.8 && sv.state === 1) {
            injected = buffering = true;
            v.pause();
            sv.interruptions++;
            setTimeout(function() {
                buffering = false;
                kick();
            }, 5200);
        }
        if (buffering) sv.state = 3;
    };
})();
