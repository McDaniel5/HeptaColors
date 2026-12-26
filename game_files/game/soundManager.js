class SoundManager {
    constructor() {
        this.ctx = new (window.AudioContext || window.webkitAudioContext)();
        this.buffers = {};
        this.chargeSource = null; // Dedicated tracker just for the charge sound
        this.muted = false;
    }

    async loadSound(name, url) {
        try {
            const response = await fetch(url);
            const arrayBuffer = await response.arrayBuffer();
            this.buffers[name] = await this.ctx.decodeAudioData(arrayBuffer);
        } catch (e) {
            console.error(`Failed to load sound: ${name}`, e);
        }
    }

    // Standard play method for one-shot sounds (bounce, hazard, dot, launch)
    async play(name) {
        if (this.muted || !this.buffers[name]) return;
        if (this.ctx.state === 'suspended') {
            await this.ctx.resume();
        }

        const source = this.ctx.createBufferSource();
        source.buffer = this.buffers[name];
        source.connect(this.ctx.destination);
        source.start(0);
    }

    // Special method specifically for starting the looping/held charge sound
    async startCharge(name) {
        if (this.muted || !this.buffers[name] || this.chargeSource) return;
        if (this.ctx.state === 'suspended') {
            await this.ctx.resume();
        }

        const source = this.ctx.createBufferSource();
        source.buffer = this.buffers[name];
        //source.loop = true;
        source.connect(this.ctx.destination);
        source.start(0);
        this.chargeSource = source;
    }

    // Special method specifically for stopping the charge sound
    stopCharge() {
        if (this.chargeSource) {
            try {
                this.chargeSource.stop(0);
                this.chargeSource.disconnect();
            } catch (e) {
                // Ignore if already finished
            }
            this.chargeSource = null;
        }
    }
}

const sounds = new SoundManager();