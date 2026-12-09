// Main UI Controller Logic
function switchTab(tabName) {
    ['files', 'telemetry', 'terminal', 'config'].forEach(tab => {
        const panel = document.getElementById(`panel-${tab}`);
        const btn = document.getElementById(`tab-${tab}`);
        if (tab === tabName) {
            panel.classList.remove('hidden');
            btn.classList.add('border-cyan-400', 'bg-slate-800/80', 'text-cyan-400');
            btn.classList.remove('border-transparent', 'text-slate-400');
        } else {
            panel.classList.add('hidden');
            btn.classList.remove('border-cyan-400', 'bg-slate-800/80', 'text-cyan-400');
            btn.classList.add('border-transparent', 'text-slate-400');
        }
    });
}

const canvas = document.getElementById('stream-canvas');
if (canvas) {
    const ctx = canvas.getContext('2d');
    canvas.width = 360;
    canvas.height = 760;

    // Background preview pattern
    ctx.fillStyle = '#090d16';
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.fillStyle = '#1e293b';
    ctx.font = '12px monospace';
    ctx.fillText('Awaiting Android Video Stream...', 70, 380);

    canvas.addEventListener('mousemove', (e) => {
        const rect = canvas.getBoundingClientRect();
        const x = Math.round(((e.clientX - rect.left) / rect.width) * 100);
        const y = Math.round(((e.clientY - rect.top) / rect.height) * 100);
        document.getElementById('pos-x').innerText = `${x}%`;
        document.getElementById('pos-y').innerText = `${y}%`;
    });

    canvas.addEventListener('click', (e) => {
        const rect = canvas.getBoundingClientRect();
        const x = Math.round(((e.clientX - rect.left) / rect.width) * 100);
        const y = Math.round(((e.clientY - rect.top) / rect.height) * 100);
        console.log(`[TOUCH EVENT] Tap at X: ${x}%, Y: ${y}%`);
    });
}

function sendKey(keyCode) {
    console.log(`[KEY EVENT] Dispatching KeyCode: ${keyCode}`);
}

function executeShellCommand() {
    const input = document.getElementById('terminal-input');
    const output = document.getElementById('terminal-output');
    if (input.value.trim() !== '') {
        const cmd = input.value;
        const line = document.createElement('div');
        line.innerText = `$ ${cmd}`;
        output.appendChild(line);
        input.value = '';
        output.scrollTop = output.scrollHeight;
    }
}
