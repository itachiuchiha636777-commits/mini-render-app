const hasNative = typeof window.Android !== "undefined";
let currentIp = "127.0.0.1";
let currentPort = 8080;
let serverRunning = false;

function switchTab(name, btn) {
 document.querySelectorAll(".tab").forEach((el) => el.classList.remove("active"));
 document.querySelectorAll(".nav-btn").forEach((el) => el.classList.remove("active"));
 document.getElementById("tab-" + name).classList.add("active");
 if (btn) btn.classList.add("active");
 if (name === "apps") refreshApps();
 if (name === "files") refreshFolder();
 if (name === "logs") syncLogs();
}

function formatUptime(sec) {
 const hrs = Math.floor(sec / 3600);
 const mins = Math.floor((sec % 3600) / 60);
 return hrs > 0 ? `${hrs}h ${mins}m` : `${mins}m`;
}

function refreshStats() {
 if (!hasNative) return;
 try {
  const s = JSON.parse(Android.getStats());
  currentIp = s.ip;
  currentPort = s.port;
  serverRunning = s.running;

  document.getElementById("topIp").innerText = `${s.ip}:${s.port}`;
  document.getElementById("statRam").innerText = `${s.freeRamMb} MB`;
  document.getElementById("statRamTotal").innerText = `of ${s.totalRamMb} MB`;
  document.getElementById("statStorage").innerText = `${s.freeStorageGb} GB`;
  document.getElementById("statStorageTotal").innerText = `of ${s.totalStorageGb} GB`;
  document.getElementById("statCores").innerText = `${s.cores} Cores`;
  document.getElementById("statUptime").innerText = formatUptime(s.uptimeSec);

  const dot = document.getElementById("serverDot");
  const txt = document.getElementById("serverStateText");
  const btn = document.getElementById("btnMasterToggle");
  if (s.running) {
   dot.classList.add("on");
   txt.innerText = "ONLINE";
   txt.style.color = "#10b981";
   btn.innerText = "STOP";
   btn.className = "btn btn-red";
  } else {
   dot.classList.remove("on");
   txt.innerText = "OFFLINE";
   txt.style.color = "#f87171";
   btn.innerText = "START";
   btn.className = "btn btn-green";
  }

  const rt = JSON.parse(Android.getRuntimeStatus());
  const rtText = document.getElementById("runtimeText");
  const rtBtn = document.getElementById("btnSetupRuntime");
  if (rt.ready) {
   rtText.innerText = "Alpine Linux + Node.js + Git Ready";
   rtText.style.color = "#34d399";
   rtBtn.innerText = "Ready";
  } else if (!rt.prootReady) {
   rtText.innerText = "Add libproot.so in jniLibs for Node Deploy";
   rtText.style.color = "#fbbf24";
  } else {
   rtText.innerText = "Tap Setup for 1-time Node.js install";
   rtText.style.color = "#38bdf8";
  }
 } catch (e) {}
}

function toggleServer() {
 if (!hasNative) return alert("Run inside Android APK");
 const port = parseInt(document.getElementById("serverPort").value, 10) || 8080;
 if (serverRunning) {
  Android.stopServer();
 } else {
  Android.startServer(port);
 }
 setTimeout(refreshStats, 500);
}

function openMainServer() {
 if (!hasNative) return;
 Android.openUrl(`http://${currentIp}:${currentPort}/`);
}

function setupRuntime() {
 if (!hasNative) return;
 Android.setupRuntime();
 switchTab("logs", document.querySelectorAll(".nav-btn")[4]);
}
/*
function deployNewApp() {
  const name = document.getElementById("inpAppName").value.trim();
  const repo = document.getElementById("inpRepoUrl").value.trim();
  const cmd = document.getElementById("inpStartCmd").value.trim();
  if (!repo) return alert("GitHub repo URL daalein!");
  if (!hasNative) return alert("Run inside Android APK");

  Android.deployApp(name, repo, cmd);
  document.getElementById("inpAppName").value = "";
  document.getElementById("inpRepoUrl").value = "";
  switchTab("logs", document.querySelectorAll(".nav-btn")[4]);
}*/
let currentPublicUrl = "";

function startPublicTunnel() {
 if (!hasNative) return alert("Run inside Android APK");
 const port = parseInt(document.getElementById("tunnelPort").value, 10) || 8080;
 document.getElementById("publicUrlText").innerText = "Creating https:// link...";
 Android.startTunnel(port);
}

function stopPublicTunnel() {
 if (!hasNative) return;
 currentPublicUrl = "";
 document.getElementById("publicUrlText").innerText = "Not live yet";
 Android.stopTunnel();
}

function openPublicUrl() {
 if (!currentPublicUrl) return alert("Pehle Make Public dabayein!");
 if (hasNative) Android.openUrl(currentPublicUrl);
}

function deployNewApp() {
 const name = document.getElementById("inpAppName").value.trim();
 const repo = document.getElementById("inpRepoUrl").value.trim();
 const cmd = document.getElementById("inpStartCmd").value.trim();
 const dbUri = document.getElementById("inpDbUri").value.trim();
 if (!repo) return alert("GitHub repo URL daalein!");
 if (!hasNative) return alert("Run inside Android APK");

 Android.deployApp(name, repo, cmd, dbUri);
 document.getElementById("inpAppName").value = "";
 document.getElementById("inpRepoUrl").value = "";
 document.getElementById("inpDbUri").value = "";
 switchTab("logs", document.querySelectorAll(".nav-btn")[4]);
}
function refreshApps() {
 if (!hasNative) return;
 const listEl = document.getElementById("appsList");
 const apps = JSON.parse(Android.getApps());
 if (!apps.length) {
  listEl.innerHTML = `<div class="card empty-box">Abhi koi app deploy nahi hai.</div>`;
  return;
 }
 listEl.innerHTML = apps
  .map((a) => {
   const isRun = a.status === "RUNNING";
   const directUrl = `http://${currentIp}:${a.port}`;
   return `
      <div class="app-card">
        <div class="row-between">
          <div>
            <div class="section-title">${a.name}</div>
            <div class="mono link-text">${directUrl}</div>
          </div>
          <span class="badge ${isRun ? "badge-run" : "badge-stop"}">${a.status}</span>
        </div>
        <div class="sub">${a.repoUrl}</div>
        <div class="app-actions">
          <button class="btn btn-blue" onclick="openAppUrl('${directUrl}')">Open</button>
          <button class="btn btn-green" onclick="Android.restartApp('${a.id}')">Start</button>
          <button class="btn btn-outline" onclick="Android.stopApp('${a.id}')">Stop</button>
          <button class="btn btn-red" onclick="Android.deleteApp('${a.id}')">Del</button>
        </div>
      </div>`;
  })
  .join("");
}

function openAppUrl(url) {
 if (hasNative) Android.openUrl(url);
}

function pickFolder() {
 if (hasNative) Android.pickFolder();
}

function refreshFolder() {
 if (!hasNative) return;
 const info = JSON.parse(Android.getSharedFolderInfo());
 document.getElementById("folderName").innerText = info.name;
 document.getElementById("folderUrl").innerText = info.url;
}

function openSharedFolder() {
 if (!hasNative) return;
 const info = JSON.parse(Android.getSharedFolderInfo());
 Android.openUrl(info.url);
}

function syncLogs() {
 if (!hasNative) return;
 const box = document.getElementById("logConsole");
 box.textContent = Android.getRecentLogs() || "[LOGS] Empty";
 box.scrollTop = box.scrollHeight;
}

function clearLogs() {
 if (hasNative) Android.clearLogs();
 document.getElementById("logConsole").textContent = "[LOGS] Cleared";
}

function allowBattery() {
 if (hasNative) Android.requestBatteryExemption();
}
/*
window.onNativeLog = function (line) {
 const box = document.getElementById("logConsole");
 box.textContent += "\n" + line;
 box.scrollTop = box.scrollHeight;
};*/
window.onNativeLog = function (line) {
 if (line.startsWith("[PUBLIC_URL] ")) {
  const val = line.replace("[PUBLIC_URL] ", "").trim();
  currentPublicUrl = val === "OFF" ? "" : val;
  document.getElementById("publicUrlText").innerText = currentPublicUrl || "Not live yet";
 }
 const box = document.getElementById("logConsole");
 box.textContent += "\n" + line;
 box.scrollTop = box.scrollHeight;
};

window.onNativeRefresh = function () {
 refreshStats();
 refreshApps();
 refreshFolder();
};

refreshStats();
refreshFolder();
setInterval(refreshStats, 2500);
