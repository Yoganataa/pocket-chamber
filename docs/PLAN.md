# Rencana Pengembangan Pocket Chamber

Tanggal revisi: 26 Desember 2026
Status: rencana dibekukan dan Tahap 1A dimulai setelah revisi threat model, rotasi JWT secret, peringatan agent shell, dan inventaris kredensial disk. Detail Tahap 3 dan 4 adalah arah awal dan ditinjau ulang setelah data spike 1A.
Basis repo: `Yoganataa/pocket-chamber`, branch `main`, commit `2c6fd88` (`fix: warn about agent shell and honor prompt opt-out`)

## Tujuan

Pocket Chamber menjadi agent harness coding lokal yang lancar dipakai di Android nonroot untuk kebutuhan development sehari-hari: web Node/JavaScript/TypeScript, bot dan script Python, CLI, Git/SSH, dev server, dan preview web.

## Ruang lingkup

Satu arsitektur saja: **strict native Termux/Bionic tertanam di dalam aplikasi**. Tidak ada aplikasi Termux eksternal, rootfs, PRoot, root, dan Droidspaces.

### Yang didukung

1. OpenChamber dan OpenCode berjalan lokal di `127.0.0.1` dan tampil di WebView yang sudah di-hardening.
2. Proyek web JavaScript/TypeScript dengan Node, npm, dan tool proyek lain di `~/.local/bin` atau project-local.
3. Python, pip, venv, SQLite, dan script atau bot Python.
4. Git, SSH, curl, Bash, ripgrep, `jq`, `fd`, `tree`, `zip/unzip`, `rsync`, `tmux`, dan CLI dasar.
5. Akses file proyek lewat aplikasi Files dengan `DocumentsProvider`.
6. Backup dan restore manual ke folder pilihan pengguna lewat SAF.
7. Job manager untuk dev server dan bot: start, stop, restart, log, port, dan preview localhost yang terisolasi.
8. Doctor perangkat untuk RAM, storage, baterai, ABI, kompatibilitas tool Bionic, dan anggaran phantom process.

### Yang tidak termasuk

- PRoot, proot-distro, rootfs, dan kompatibilitas Linux umum.
- Droidspaces, container kernel, systemd, Docker, dan Podman.
- Android development di Android: JDK, Gradle, SDK, `aapt2`, dan NDK.
- Bun sebagai runtime host dan Termux `opencode`.
- Izin storage luas dan working directory di shared storage.
- Play Store sebagai target distribusi utama.
- Menjanjikan semua binary Linux kompatibel.
- Menjanjikan kompilasi native addon npm atau C-extension Python di perangkat di luar Build Pack opsional yang lolos spike.
- Menjadikan preview sebagai batas keamanan filesystem atau proses; isolasi preview hanya berlaku di lapisan browser/WebView.

`REQUEST_INSTALL_PACKAGES` tetap hanya untuk update host Pocket Chamber.

## Baseline repo

- Host `0.3.1`, `versionCode 4`, `minSdk 28`, `targetSdk 28`, `arm64-v8a` saja.
- OpenChamber host-managed lewat katalog bertanda tangan ECDSA P-256.
- OpenCode `2.6.7` berjalan sebagai server bawaan OpenChamber dengan adapter PTY Android.
- Runtime native memakai Node.js `24.24.0`, npm `12.2.3`, serta paket Termux/Bionic terpin.
- Paket `.deb` runtime masih diunduh dari `packages-cf.termux.dev`; versi lama dapat hilang saat upstream memperbarui repositori.
- Host updater bertanda tangan, verifikasi APK/package/signer, dan handoff package installer sudah berjalan.
- Health check startup sekarang menunggu listener loopback terbuka sebelum polling `/health`.
- 232 unit test Android dan 21 test JavaScript lulus, termasuk test opt-out prompt dan pemindahan blok `.bashrc`. Belum ada instrumentation test suite dan CI belum memiliki perangkat arm64.
- Workspace masih app-private di `files/workspace`; import/export lewat SAF; uninstall menghapus proyek.
- `allowBackup=false`; backup manual lewat SAF akan menjadi jalur keselamatan pengguna.
- Ukuran total runtime, jumlah paket final, waktu start, dan pemakaian RAM perlu diukur ulang sebelum rilis fitur baru.

### Temuan audit yang mengubah rencana

- `ServerEngine` meneruskan `OPENCHAMBER_UI_PASSWORD` dan `OPENCODE_SERVER_PASSWORD` ke environment server. Pada uji lokal `@openchamber/web` 2.12.0 di Linux x64, shell lewat `POST /api/shell` dapat membaca environment tersebut, dan `/proc/$PPID/environ` masih menyimpan environment awal. Perilaku ini harus direproduksi di perangkat Android asli.
- Password yang sama juga membuka kemungkinan shell menyetujui permission OpenCode sendiri lewat API `permission/.../reply`. Ini harus diuji sebagai bagian dari spike keamanan.
- API key provider dan konfigurasi rahasia di HOME runtime berada pada UID yang sama, sehingga harus dianggap dapat dibaca agent sampai ada secret broker atau isolasi lain.
- WebView saat ini memakai `CookieManager.getInstance()` global. Cookie tidak dipisahkan berdasarkan port, jadi dev server di port lain tetap satu host dengan OpenChamber.
- `ProcessExecutor.terminate()` menyapu proses se-UID yang `cmdline` atau `environ`-nya mengandung path runtime. Job dengan `HOME` atau `PATH` runtime dapat ikut mati saat server stop atau restart.
- `README.md` sudah mencatat batas phantom process Android 12+: default 32 proses per aplikasi.
- OpenChamber menyimpan secret penanda sesi UI di `OPENCHAMBER_DATA_DIR/jwt-secret`. Pada uji lokal Linux x64, membaca file itu saja cukup untuk membuat cookie sesi palsu tanpa password dan mengakses endpoint terautentikasi; perilaku ini wajib direproduksi di Android.
- OpenChamber juga menulis `OPENCHAMBER_DATA_DIR/git-credential-endpoint.json` berisi URL callback loopback dan secret Bearer dengan mode 0600. Menurut kode upstream, endpoint `POST /api/git/repository-credential` memakai secret itu untuk mengembalikan kredensial Git terkelola untuk repository dan remote yang cocok dengan binding; `cwd` dikirim di isi request sehingga shell tidak perlu menjalankan Git di repository terikat. Shell yang dapat membaca file ini dapat meminta kredensial repository terikat mana pun dengan mengirim `cwd`-nya. Cakupan akses ini belum diuji di Android dan wajib masuk inventaris kredensial disk bersama `jwt-secret` serta `.git/config`.
- Terminal terintegrasi OpenChamber menyalin `process.env` server saat spawn PTY. Menempatkan password atau `OPENCODE_JWT_SECRET` hanya di environment proses server tidak mencegah warisan ke terminal, `/api/shell`, atau `/proc/$PPID/environ`. Penyaringan wajib dilakukan saat spawn PTY, misalnya lewat preload atau hook, dan terminal terintegrasi masuk kasus uji gate.
- Build `0.3.1` sudah menyediakan agent shell lewat OpenCode. Agent shell harus diperlakukan sebagai fitur yang sudah beredar, bukan fitur yang belum aktif.

## Keputusan arsitektur

### 1. Runtime core tetap immutable

- Core runtime berisi Node/npm, OpenChamber, OpenCode bawaan, dan utilitas inti yang dikelola host.
- Reinstall runtime dan update OpenChamber tidak boleh menghapus tool pengguna.
- Tool tambahan dipasang di luar core, lalu dihubungkan kembali setelah core diperbarui.
- Path yang diganti saat update core adalah `usr` dan `openchamber`; `workspace`, `home`, `openchamber-data`, dan pack terpasang wajib dipertahankan. Test reinstall harus membuktikan pack dan tool pengguna tetap berjalan.
- Detail prefix dan overlay tool pack harus dibuktikan dengan spike sebelum skema katalog dibekukan.
- Semua paket Termux `.deb` yang dipin harus dicerminkan ke release milik proyek sebelum menambah pack. Mirror tetap memverifikasi SHA-256 dan menyimpan metadata sumber serta lisensi.
- Untuk paket dengan lisensi yang mewajibkan penyediaan source, misalnya GPL, mirror juga harus menyediakan source atau jalur resmi untuk memperoleh source pada release yang sama. Metadata lisensi saja tidak cukup.

### 2. Workspace hybrid

- Working copy kanonis tetap di `files/workspace` app-private agar symlink, executable bit, lock file, watcher, dan `node_modules` bekerja normal.
- `DocumentsProvider` mengekspos root "Pocket Chamber Projects" ke aplikasi Files dan pemilih file Android.
- Provider wajib memvalidasi canonical path dan menolak symlink yang keluar dari root proyek, termasuk symlink ke data privat aplikasi.
- Tombol **Hubungkan penyimpanan** meminta folder SAF, misalnya `Documents/PocketChamber`, untuk backup terlihat dan pertukaran file.
- Tidak ada izin storage luas dan tidak ada symlink ke `/storage/emulated/0` di core.
- Backup dan restore memakai arsip tunggal di dalam folder SAF, bukan salinan file mentah, agar executable bit, mode file, dan symlink relatif tetap terjaga.
- Arsip menolak absolute path, traversal, symlink keluar root proyek, socket/FIFO/device node, serta total ukuran atau jumlah file di luar batas. Restore memakai staging, verifikasi manifest dan hash per file, lalu swap atomik ke workspace; workspace aktif tidak ditimpa sebagian.
- Default backup mengecualikan cache, build output, dependency yang dapat dibangun ulang (`node_modules`, venv), dan file sensitif. `.git` default disertakan sebagai metadata proyek dan dapat dikecualikan pengguna.
- Sebelum backup, deteksi kredensial di `.git/config` (misalnya token di URL remote) dan file sensitif lain. Pengguna harus diberi peringatan atau nilai diredaksi; backup tidak boleh menyertakan token diam-diam.
- Backup manual adalah salinan yang tetap ada setelah aplikasi di-uninstall. Setelah uninstall, pengguna harus memilih ulang folder SAF karena izin persisten ikut hilang; aplikasi tidak bisa membaca backup lama tanpa restore atau import dari folder tersebut.

### 3. Toolchain pack manager

- Katalog tool pack memakai skema dan signing key terpisah dari katalog OpenChamber.
- Setiap pack mencantumkan nama, versi, kompatibilitas core/ABI, dependency, ukuran unduhan dan terpasang, sumber, checksum, lisensi, file yang dimiliki, dan doctor check.
- Artifact memakai HTTPS dengan ukuran dan SHA-256 terpin, ekstraksi aman, staging, aktivasi atomik, rollback, dan uninstall.
- Pack tidak boleh menimpa file core. Konflik file antarpack harus ditolak atau diselesaikan lewat dependency yang eksplisit.
- Pack memakai prefix terpisah di luar core. Shebang, RPATH/ELF interpreter, dan path konfigurasi wajib lulus uji relokasi sebelum pack diaktifkan.
- Jika pack tidak dapat direlokasi dengan andal, pack tersebut tidak masuk skema pack manager. Pilihannya hanya artifact self-contained yang lolos uji, dibundel ulang ke core release, atau ditolak dengan pesan yang jelas. Jangan menyalin file pack ke prefix core.
- Reinstall core harus mempertahankan pack terpasang dan memvalidasi ulang kompatibilitasnya.
- Custom runtime `.tar.xz` tetap dipertahankan sebagai jalur advanced yang mengganti runtime core. Pack manager adalah jalur tambahan, bukan pengganti custom runtime.

Batas dukungan ekosistem:

- JavaScript/TypeScript: JavaScript/TypeScript murni dan paket npm dengan prebuild Android arm64 atau tanpa native addon. `node-gyp` dan native addon tidak dijanjikan di core; Build Pack opsional hanya boleh ditambahkan jika spike toolchain Bionic/NDK lolos.
- Python: Python, stdlib, pip, venv, SQLite, dan paket pure-Python. Wheel PyPI `manylinux` tidak dianggap kompatibel Bionic; paket dengan C extension membutuhkan wheel Android/Termux, source build lewat Build Pack opsional, atau ditolak dengan pesan doctor.

Pack awal:

1. **CLI Pack**: OpenSSH, `jq`, `fd`, `tree`, `zip/unzip`, `rsync`, `tmux`, editor, dan utilitas dasar.
2. **Python Pack**: Python, pip, venv, SQLite, dan utilitas dasar.

Tool JavaScript tambahan, seperti TypeScript atau framework proyek, dipasang lewat npm di proyek atau `~/.local`, bukan dijadikan pack sistem. Native addon dan C-extension tetap mengikuti batas dukungan di atas dan harus terdeteksi oleh doctor.

### 4. Threat model dan keamanan agent

Batas perlindungan:

- **Dilindungi:** kesalahan operasional agent dan prompt injection biasa yang memakai jalur kebocoran umum. Kasus uji konkret:
  - environment shell, job, `/api/shell`, terminal terintegrasi (PTY), dan `/proc/$PPID/environ` tidak memuat `OPENCHAMBER_UI_PASSWORD`, `OPENCODE_SERVER_PASSWORD`, atau `OPENCODE_JWT_SECRET`;
  - `openchamber-data/jwt-secret` tidak ada saat server berjalan, cookie yang dibuat dari secret lama ditolak setelah restart, dan `/api/config/settings`, `/api/fs/home`, serta `/api/permission/request` menolak akses tanpa sesi sah;
  - self-approval `permission/.../reply` memakai kredensial yang terlihat dari shell gagal;
  - log dan dump diagnostik tidak memuat password atau token.
- **Tidak dilindungi:** agent atau tool yang sengaja menyerang proses lain dengan UID yang sama. Ia tetap dapat membaca atau menulis file app-private, database, konfigurasi, kode server/preload, dan secret di HOME, lalu menunggu start berikutnya atau mengubah perilaku server. Ia juga dapat membaca `git-credential-endpoint.json`; shell yang dapat membaca file ini dapat meminta kredensial repository terikat mana pun dengan mengirim `cwd`-nya. Gate tidak boleh menjanjikan isolasi OS atau self-approval tertutup terhadap penyerang sadar se-UID.

Aturan dan mitigasi:

- Mode read-only, ask, dan full-access adalah guardrail kebijakan, bukan sandbox OS. Proses agent tetap berjalan dengan UID aplikasi.
- Secret JWT UI: host membuat `OPENCODE_JWT_SECRET` acak baru setiap start server, mengirimnya hanya ke environment proses server, menghapus `openchamber-data/jwt-secret` lama, dan memastikan variabel itu tidak diwariskan ke shell, job, terminal terintegrasi, atau proses anak yang tidak memerlukannya. Konsekuensi yang diterima: sesi UI lama invalid setelah restart dan global sign-out OpenChamber tidak tersedia saat env secret dipakai.
- Terminal terintegrasi menyalin environment server. Penyaringan harus terjadi saat spawn PTY, bukan hanya di launcher job, dan wajib diuji terhadap `/api/terminal/create`, WebSocket terminal, `/api/shell`, serta `/proc`.
- Inventory kredensial disk minimal mencakup `openchamber-data/jwt-secret`, `openchamber-data/git-credential-endpoint.json`, dan `.git/config` proyek. File endpoint Git diperlakukan sebagai capability lokal: jangan masuk backup, log, dump diagnostik, atau arsip yang dibagikan. Akses kredensial Git terkelola lewat endpoint tidak dianggap terlindungi dari shell se-UID; cakupannya didokumentasikan dari spike.
- Sanitasi environment saja tidak cukup untuk menutup kebocoran password karena environment awal tetap dapat dibaca lewat `/proc`.
- Spike Tahap 1A harus menguji di perangkat Android asli:
  - kebocoran password lewat environment, `/api/shell`, terminal terintegrasi/PTY, dan `/proc/$PPID/environ`;
  - kebocoran `OPENCODE_JWT_SECRET`, absennya `jwt-secret` di disk, dan penolakan cookie dari secret lama;
  - `git-credential-endpoint.json`: baca URL dan secret, panggil endpoint dengan `cwd` repository terikat yang berbeda dan tanpa binding, serta mode System; dokumentasikan kredensial apa yang dapat diminta shell;
  - native addon `prctl(PR_SET_DUMPABLE, 0)` pada proses yang memegang secret;
  - pembersihan environment proses anak, terminal PTY, atau hook yang setara;
  - penolakan self-approval permission OpenCode lewat endpoint `permission/.../reply`.
- Mitigasi yang layak dapat berupa kombinasi `prctl`, hook preload, sanitasi environment, atau secret broker. Pilihannya ditentukan oleh hasil spike.
- Gate Tahap 1A bersifat fail-closed untuk rilis berikutnya. Jika kasus uji threat model masih gagal setelah mitigasi awal, job manager, pack manager, dan fitur baru yang bergantung pada shell tidak boleh dirilis. Opsi lanjutan yang harus diuji: secret broker atau pipe yang tidak melewati environment, `prctl` pada semua pemegang secret, hook preload, dan guard host-side pada endpoint permission/reply.
- Build `0.3.1` sudah menjalankan agent shell lewat OpenCode dan tidak bisa ditutup oleh gate baru. Peringatan bahwa agent berjalan se-UID tanpa isolasi OS sudah ditambahkan ke README, SECURITY, dan UI (Welcome serta Settings).
- Jika opsi lanjutan tetap gagal, scope fitur baru diturunkan menjadi UI tanpa agent shell atau pengembangan fitur dihentikan sampai desain baru lolos. Jangan menunda gate ini sambil melanjutkan fitur yang bergantung pada secret.
- Kriteria keamanan mengikuti threat model: lulus daftar kasus uji, bukan jaminan isolasi penuh atau ketahanan terhadap penyerang sadar se-UID.
- API key provider, konfigurasi rahasia di HOME, dan file runtime lain pada UID yang sama harus dianggap dapat dibaca agent sampai ada desain broker yang lebih kuat.
- Password dan token tidak boleh muncul di log. Log tetap dibatasi dan diredaksi.
- SSH key dan kredensial Git dipisahkan dari backup proyek secara default.
- Audit log dicatat sebagai riwayat operasional, bukan bukti tamper-proof.

### 5. Job dan preview

- Job manager dikelola host, bukan bergantung pada terminal mentah.
- Sebelum Tahap 4, buat process ownership registry yang mencatat job ID, root PID, PGID, SID, waktu mulai dari `/proc/<pid>/stat`, token kepemilikan, dan scope pemilik. `ProcessExecutor.terminate()` harus dibatasi pada scope server atau job yang dimaksud, bukan menyapu semua proses se-UID yang memuat path runtime.
- Perluas wrapper `/system/bin/setsid -w` yang sudah dipakai `ProcessExecutor`: setiap server atau job mendapat process group/session baru dengan token kepemilikan di environment. Cleanup mengirim sinyal ke PGID lalu memindai `/proc` untuk PID dengan token yang sama; PID reuse dicegah dengan mencocokkan waktu mulai. Dilarang membunuh proses berdasarkan UID atau path runtime saja.
- Proses yang membersihkan environment sendiri lalu lepas dari process group dengan `setsid` atau double-fork tidak dapat dijamin tanpa root atau cgroup. Perilaku `setsid`, double-fork, `tmux`, npm spawn, dan Python multiprocessing wajib diuji; risiko sisa didokumentasikan dan dilaporkan doctor. Jangan mengklaim cleanup penuh untuk proses adversarial.
- Setiap job memiliki command, status, PID/process tree, port, log terbatas, stop, restart, dan kebijakan saat OpenChamber restart.
- Batas resource yang realistis: batas ukuran log, batas jumlah proses, pemantauan memory/storage, peringatan baterai, dan kill process tree. Jangan menjanjikan isolasi cgroup penuh.
- Phantom process Android 12+ dianggarkan sebagai bagian lifecycle job. Jangan memakai workaround shell `am set-...`.
- Preview dev server dan prosesnya tetap se-UID dengan OpenChamber, jadi isolasi preview hanya berlaku untuk cookie, storage WebView, dan `WebHostBridge`, bukan batas keamanan filesystem atau proses.
- Port loopback dapat dijangkau aplikasi lain di perangkat, dan dev server preview umumnya tanpa autentikasi. Job manager wajib default bind ke `127.0.0.1`, memberi peringatan jika perintah bind ke `0.0.0.0`, dan mendokumentasikan bahwa preview bukan layanan terautentikasi.
- Preview dev server tidak boleh berbagi cookie, storage, atau `WebHostBridge` dengan OpenChamber. Karena cookie tidak dibedakan per port, preview harus memakai profil WebView/cookie store terpisah atau hostname/origin yang berbeda. Dukungan WebView Multi-Profile pada minSdk 28 harus diverifikasi di perangkat.
- Fallback isolasi preview jika Multi-Profile tidak tersedia: origin host berbeda yang tetap loopback, misalnya `localhost` dibanding `127.0.0.1` atau alamat loopback lain, dengan `networkSecurityConfig` tetap loopback-only. Resolusi host, cookie, storage, dan bridge harus diuji silang. Jika tidak ada fallback yang lolos, fitur preview ditahan dan tidak boleh dimuat di WebView yang sama.
- Integrasi UI memakai layar Compose host atau bridge. Source OpenChamber tidak dipatch.

### 6. Distribusi, `targetSdk`, dan verifikasi developer

- `targetSdk=28` adalah batasan tetap Route A untuk eksekusi file di app storage.
- Peninjauan `targetSdk` jangka panjang atau desain eksekusi pengganti ditunda ke ulasan terpisah dan tidak memblokir roadmap core. Perubahan `targetSdk` tetap memerlukan desain eksekusi pengganti yang lolos uji.
- Pocket Chamber adalah aplikasi sideload. Profil Play Store tidak menjadi target sampai ada desain eksekusi pengganti.
- Update host memakai APK bertanda tangan dan konfirmasi package installer.
- Kustodi dan rotasi signing key host serta katalog perlu didokumentasikan sebelum rilis luas.
- Verifikasi developer Android:
  - Sejak 30 September 2026, aturan verifikasi berlaku untuk instalasi dari participating stores di Indonesia, Brazil, Singapore, dan Thailand pada perangkat certified Android 8+.
  - Direct sideload di luar participating store belum diblokir pada fase ini, dan ADB tetap dapat memasang aplikasi seperti biasa.
  - Mulai Januari 2027 perluasan global berlaku bertahap ke semua sumber instalasi. Advanced flow membutuhkan setup sekali, menunggu 24 jam, dan update aplikasi unregistered membutuhkan advanced flow atau ADB.
  - Keputusan produk: daftarkan Pocket Chamber melalui developer verification dan registrasi package, termasuk jalur open-source/full distribution yang tersedia, sebelum rollout global 2027. Play Store tetap bukan target distribusi. Sideload dan ADB tetap dipakai untuk build pengujian.
  - Referensi resmi: <https://developer.android.com/developer-verification>

## Roadmap

Tahap 1A adalah gate yang dikerjakan sekarang. Tahap 2 sampai 5 adalah arah pengembangan; detail Tahap 3 dan 4 ditinjau ulang setelah data spike 1A dan tidak dianggap spesifikasi beku.

### Tahap 1A: Gate keamanan dan model proses

Tujuan: membuktikan atau menggagalkan asumsi keamanan dan ownership sebelum fitur baru yang bergantung pada agent atau shell dibuka. Tahap 1B boleh berjalan paralel selama tidak menambah job manager, pack manager, atau fitur shell baru.

Pekerjaan:

- Pastikan peringatan build `0.3.1` yang sudah ditambahkan di README, SECURITY, dan UI (Welcome serta Settings) menyatakan agent shell berjalan se-UID tanpa isolasi OS.
- Siapkan akses ke minimal satu perangkat Android arm64 untuk spike dan instrumentation, baik fisik, self-hosted runner, maupun device farm.
- Lakukan spike di perangkat Android asli untuk:
  - kebocoran password dan `OPENCODE_JWT_SECRET` lewat environment, `/api/shell`, terminal terintegrasi/PTY, `/proc/$PPID/environ`, file `openchamber-data/jwt-secret`, serta penolakan cookie dari secret lama;
  - cakupan `openchamber-data/git-credential-endpoint.json`: baca URL dan secret, panggil endpoint dengan `cwd` repository terikat yang cocok dan berbeda, tanpa binding, dan mode System untuk mendokumentasikan akses shell;
  - mitigasi `prctl(PR_SET_DUMPABLE, 0)`, pembersihan environment anak, penyaringan spawn PTY, hook preload, dan secret broker/pipe;
  - self-approval permission OpenCode lewat endpoint `permission/.../reply`;
  - perilaku phantom process API 31+ dengan workload Node, dev server, bot, dan tmux;
  - process ownership dengan PID, PGID, SID, token, `setsid`, double-fork, npm spawn, dan Python multiprocessing.
- Terapkan mitigasi secret, terminal, dan ownership yang lolos spike.
- Rilis mitigasi yang lolos sebagai update host, lalu verifikasi update dari `0.3.1`.
- Dokumentasikan hasil spike, risiko sisa, dan keputusan gate 1A.

Kriteria lulus (gate):

- Kasus uji threat model lulus: shell, job, `/api/shell`, dan terminal terintegrasi tidak mewarisi password atau token server, `openchamber-data/jwt-secret` dihapus dan cookie dari secret lama ditolak setelah restart, mitigasi `/proc` terverifikasi, self-approval permission OpenCode memakai kredensial bocor gagal, dan risiko sisa se-UID terdokumentasi.
- Mitigasi yang lolos dirilis sebagai update host dan update dari build `0.3.1` terverifikasi.
- Cleanup server atau job hanya mengenai scope pemiliknya, membunuh process tree yang terdaftar, dan tidak menyapu proses se-UID lain. Perilaku proses yang lepas dari PGID terdokumentasi sebagai batas.
- Temuan phantom process dan process ownership menjadi dasar anggaran Tahap 4.
- Peringatan agent shell se-UID sudah tersedia di README, SECURITY, dan UI untuk build `0.3.1`.
- Jika kriteria keamanan gagal setelah opsi lanjutan, Tahap 1A dinyatakan gagal: jangan mulai Tahap 3 dan jangan rilis job manager, pack manager, atau fitur baru yang bergantung pada shell. Build `0.3.1` yang sudah beredar tetap menampilkan peringatan; scope fitur baru diturunkan atau pengembangan dihentikan sampai desain baru lolos.

### Tahap 1B: Infrastruktur uji, pasokan paket, dan runtime dasar

Pekerjaan:

- Buat kerangka instrumentation test untuk service, akses file, SAF, dan foreground job.
- Gunakan `applicationIdSuffix` khusus test atau paket test terisolasi agar install/uninstall test tidak menghapus workspace dan data aplikasi utama.
- Mirror seluruh paket Termux `.deb` yang dipin ke release milik proyek, verifikasi SHA-256, simpan metadata sumber dan lisensi, sediakan source atau jalur resmi source untuk paket yang lisensinya mewajibkan, lalu uji instalasi baru dari mirror.
- Tetapkan Bash runtime, `PATH`, `~/.local/bin`, dan aturan shebang.
- Pastikan prompt terminal menghormati `POCKET_NO_PROMPT`, tidak menimpa `PS1` pengguna saat opt-out, dan blok `.bashrc` terkelola berada setelah konfigurasi pengguna.
- Tambah doctor dasar untuk perangkat, storage, RAM, battery optimization, dan anggaran phantom process.
- Pertahankan seluruh test Android dan JavaScript yang ada.
- Ukur baseline waktu start, RAM, storage, jumlah proses, dan konsumsi baterai pada perangkat acuan.

Kriteria lulus:

- Instalasi runtime baru berhasil dari mirror Termux tanpa bergantung pada versi upstream yang bisa hilang.
- Paket dengan lisensi yang mewajibkan source memiliki source atau jalur resmi source yang tercatat di release mirror.
- Prompt terminal menghormati opt-out `POCKET_NO_PROMPT` dan mempertahankan konfigurasi `.bashrc` pengguna.
- Instrumentation test berjalan di perangkat arm64 tanpa menyentuh data aplikasi utama.
- Baseline metrik tercatat dan anggaran kualitas di bagian berikut dikonfirmasi atau dikoreksi.
- OpenChamber tetap start, restart, stop, dan update tanpa regresi.

### Tahap 2: Workspace dan backup

Pekerjaan:

- Implementasikan `DocumentsProvider` untuk proyek.
- Validasi canonical path dan tolak symlink yang keluar dari root proyek.
- Implementasikan pemilih folder SAF dan izin persisten.
- Implementasikan backup, restore, dan export sebagai arsip tunggal dengan manifest, hash per file, staging, dan konfirmasi konflik.
- Pertahankan executable bit, mode file, dan symlink relatif di dalam proyek. Tolak socket, FIFO, device node, symlink keluar root, absolute path, dan traversal.
- Default backup mengecualikan cache, build output, dependency yang dapat dibangun ulang, dan file sensitif. `.git` default disertakan dan dapat dikecualikan pengguna.
- Deteksi kredensial di `.git/config` (token di URL remote) dan file sensitif lain sebelum backup; beri peringatan atau redaksi nilai rahasia.
- Tampilkan kartu proyek dengan Buka, Bagikan, Backup, dan Export.
- Jelaskan peringatan uninstall, lokasi backup, dan kebutuhan memilih ulang folder SAF setelah install ulang.

Kriteria lulus:

- File yang diedit agent langsung terlihat dan bisa diedit lewat aplikasi Files.
- Backup dapat dipulihkan setelah data aplikasi dihapus, reinstall, atau uninstall dengan memilih ulang folder SAF.
- Restore mempertahankan executable bit, mode file, dan symlink relatif yang valid atau menolak arsip tanpa menimpa workspace sebagian.
- Kredensial di `.git/config` dan file sensitif terdeteksi sebelum backup, lalu diberi peringatan atau diredaksi.
- Archive, restore, dan `DocumentsProvider` menolak traversal, symlink berbahaya termasuk symlink ke data privat, special file, dan konflik tanpa merusak workspace.
- Izin storage luas tidak ditambahkan.

### Tahap 3: Toolchain pack

Pekerjaan:

- Lakukan spike model prefix/overlay dengan CLI Pack dan Python Pack, termasuk shebang, ELF interpreter, RPATH, script yang meng-hardcode prefix, dan shared library.
- Tetapkan kriteria lulus spike: pack terpasang di luar core, berjalan setelah reinstall dan rollback core, tidak menulis ke core, dan konflik file terdeteksi sebelum aktivasi.
- Jika relokasi pack gagal, terapkan fallback yang sudah ditetapkan: hanya artifact self-contained yang lolos, bundel ulang ke core release, atau tolak pack. Jangan menyalin file pack ke prefix core.
- Bekukan skema katalog pack, signing key terpisah, dan metadata kompatibilitas core.
- Implementasikan install, update, rollback, uninstall, dependency, doctor, dan preflight storage.
- Pastikan pack tetap bekerja setelah reinstall atau update runtime core.
- Terapkan batas dukungan ekosistem: pure JavaScript/TypeScript dan pure-Python didukung; native addon npm dan C-extension Python hanya lewat Build Pack opsional bila spike lolos, atau ditolak dengan pesan doctor.

Kriteria lulus:

- CLI Pack dan Python Pack terpasang, terdeteksi, dan berjalan tanpa mengubah core.
- Reinstall runtime dan rollback core tidak menghapus pack; pack yang tidak kompatibel ditolak sebelum aktivasi.
- Pack dengan path, shebang, atau library yang tidak dapat direlokasi ditolak atau mengikuti fallback yang terdokumentasi.
- Tidak ada konflik file yang merusak OpenChamber, Node, atau pack lain.
- Native addon dan C-extension yang tidak kompatibel terdeteksi dengan pesan doctor dan tidak membuat proyek gagal tanpa penjelasan.

### Tahap 4: Job dan preview

Pekerjaan:

- Implementasikan process ownership registry dan integrasikan dengan `ProcessExecutor` sebelum job manager. Hapus sweep berbasis UID atau path runtime.
- Implementasikan job manager host: start, stop, restart, log, port, dan process tree dengan cleanup sesuai scope.
- Perluas wrapper `/system/bin/setsid -w` yang sudah ada di `ProcessExecutor`; jangan membangun mekanisme setsid baru. Aktifkan Session/Process Group dan token kepemilikan; uji `setsid`, double-fork, `tmux`, npm spawn, Python multiprocessing, dan PID reuse.
- Tambahkan kebijakan lifecycle saat OpenChamber restart atau aplikasi masuk background.
- Lakukan preflight isolasi preview: verifikasi WebView Multi-Profile/ProfileStore dan fallback origin host loopback berbeda, termasuk cookie, storage, dan bridge. Pastikan job manager default bind ke `127.0.0.1` dan memberi peringatan untuk bind `0.0.0.0`.
- Jika preflight tidak menemukan isolasi yang lolos, fitur preview ditahan dan tidak dirilis di WebView yang sama.
- Tambahkan hitungan dan anggaran phantom process, peringatan storage, baterai, dan background OEM.
- Uji dev server Node dan bot Python berjalan bersamaan, termasuk MCP/LSP atau tmux bila aktif.

Kriteria lulus:

- Dev server dan bot dapat dijalankan, dipantau, dihentikan, dan dijalankan ulang.
- Cleanup server hanya mematikan proses milik server; job mati atau hidup sesuai kebijakan masing-masing. Proses yang lepas dari PGID dan token terdokumentasi sebagai batas.
- Preview tidak mewarisi cookie, storage, atau bridge OpenChamber; fallback origin loopback juga lolos uji silang. Tanpa isolasi yang lolos, preview tidak tersedia.
- Workload bersamaan tetap dalam anggaran phantom process dan doctor melaporkan jumlahnya.
- Stop menutup seluruh process tree yang terdaftar sebagai tanggung jawabnya dan melepaskan wake lock serta notifikasi.

### Tahap 5: Kematangan dan distribusi

Pekerjaan:

- Lengkapi instrumentation dan end-to-end test untuk SAF, `DocumentsProvider`, job, service, process ownership, arsip backup, isolasi preview, dan relokasi pack.
- Uji pada Redmi 4A Android 11, POCO X3 NFC Android 12, Pixel 8 Android 14, dan minimal satu perangkat Android 15 atau lebih baru yang tersedia di device farm.
- Jika Android 9/10 tidak diuji, dokumentasikan bahwa `minSdk 28` hanya batas build, bukan dukungan resmi.
- Ukur ulang ukuran runtime, waktu start, pemakaian RAM, dan storage terhadap anggaran kualitas.
- Perbarui README, SECURITY, CONTRIBUTING, dan dokumentasi pengguna, termasuk koreksi versi Android minimum bila diperlukan.
- Daftarkan Pocket Chamber dan package name melalui developer verification sebelum rollout global 2027, lalu dokumentasikan status registrasi, signing key, dan jalur distribusi sideload.
- Dokumentasikan kustodi kunci dan pemulihan update host.

Kriteria lulus:

- Matriks penerimaan core lolos pada perangkat yang dinyatakan didukung.
- Tidak ada regresi pada unit test, test JavaScript, instrumentation test, dan alur update host.
- Anggaran kualitas terpenuhi; penyimpangan sudah diukur, dijelaskan, dan disetujui.
- Package terdaftar untuk verifikasi developer dan rilis sideload tetap dapat dipasang serta diperbarui sesuai kebijakan yang berlaku.

## Matriks penerimaan core

Pengguna nonroot harus dapat:

1. Memasang Pocket Chamber tanpa aplikasi Termux eksternal, root, rootfs, atau PRoot.
2. Menghubungkan provider dan menjalankan agent.
3. Membuat aplikasi web Node, memasang dependency, dan menjalankan dev server sebagai job dengan preview.
4. Membuat dan menjalankan bot Node atau Python sebagai job, membaca log, dan menghentikannya.
5. Melakukan Git clone/push melalui SSH.
6. Memakai CLI terkurasi dan MCP/LSP yang dinyatakan didukung.
7. Membuka file proyek dari aplikasi Files dan memulihkan workspace dari backup setelah reinstall atau uninstall.
8. Memahami tool yang tidak kompatibel melalui doctor.
9. Membuktikan kasus uji threat model lulus: shell, job, `/api/shell`, dan terminal terintegrasi tidak mewarisi password atau token server, `OPENCODE_JWT_SECRET` dirotasi dan `jwt-secret` dihapus, cookie dari secret lama ditolak, self-approval dengan kredensial bocor gagal, dan risiko sisa se-UID terdokumentasi.
10. Mengulangi skenario pada matriks Android yang dinyatakan didukung.
11. Memasang dan memperbarui Pocket Chamber dari rilis sideload yang terdaftar sesuai kebijakan verifikasi developer.

## Anggaran kualitas awal

Angka berikut adalah target awal yang wajib dikonfirmasi atau dikoreksi dari baseline Tahap 1B di Redmi 4A. Pengukuran memakai waktu dari aksi Start sampai `/health` siap, `dumpsys meminfo` untuk PSS total aplikasi dan proses anak, serta `du` untuk ukuran runtime. Regresi lebih dari 10% dari baseline atau pelanggaran anggaran final harus dijelaskan dan disetujui.

- Server Start sampai Ready pada Redmi 4A dengan runtime terpasang: target awal ≤ 30 detik.
- RAM total aplikasi dan proses runtime saat OpenChamber siap tanpa job: target awal ≤ 512 MB PSS.
- Ukuran runtime core dan OpenChamber terpasang tanpa model speech: target awal ≤ 1,5 GB.
- Setelah Stop: tidak ada proses node, bun, OpenCode, atau PTY milik server yang tersisa; wake lock dan notifikasi foreground dilepas.
- Reinstall runtime core: `workspace`, `home`, `openchamber-data`, dan seluruh pack terpasang tetap utuh dan tervalidasi.
- Cold start UI tetap responsif dan tidak menambah ANR atau crash pada perangkat acuan.

## Strategi verifikasi

- Unit test Android dan Robolectric untuk logika baru.
- Test JavaScript yang sudah ada dipertahankan, termasuk test shell prompt untuk `POCKET_NO_PROMPT` dan keadaan aktif.
- Instrumentation test untuk `DocumentsProvider`, SAF, foreground service, job lifecycle, process ownership, arsip backup, dan akses file.
- Instrumentation test memakai package test terisolasi atau `applicationIdSuffix` agar tidak menghapus data aplikasi utama.
- Perangkat arm64 untuk instrumentation test disediakan lewat perangkat fisik, self-hosted runner, atau device farm.
- Device test manual atau otomatis untuk alur nyata: Files, symlink provider, arsip backup/restore dan deteksi token `.git/config`, install dan relokasi pack, ketersediaan source paket GPL, native addon/wheel doctor, dev server, preview cookie/bridge dan akses loopback dari aplikasi lain, keamanan secret, phantom process, dan stop process tree.
- Verifikasi khusus secret pada perangkat Android asli: environment shell, job, `/api/shell`, terminal terintegrasi/PTY, dan `/proc`, rotasi `OPENCODE_JWT_SECRET`, absennya `jwt-secret`, penolakan cookie palsu, endpoint `/api/config/settings`/`/api/fs/home`/`/api/permission/request` tetap 401 tanpa sesi sah, dan self-approval permission OpenCode gagal.
- Verifikasi dan dokumentasikan cakupan `git-credential-endpoint.json` untuk `cwd` repository terikat yang berbeda, tanpa binding, dan mode System, serta pastikan file tidak masuk backup, log, atau dump diagnostik.
- Verifikasi prompt terminal di Android: `POCKET_NO_PROMPT`, `PS1` kustom, `.bashrc` pengguna, dan blok terkelola.
- Verifikasi cleanup ownership untuk `setsid`, double-fork, `tmux`, npm spawn, serta Python multiprocessing.
- Perangkat acuan: Redmi 4A Android 11, POCO X3 NFC Android 12, Pixel 8 Android 14, ditambah minimal satu perangkat Android 15 atau lebih baru.
- Ukur waktu start, RAM, storage, jumlah proses, dan konsumsi baterai setiap milestone terhadap anggaran kualitas.

## Risiko utama dan penanganannya

| Risiko | Penanganan |
| --- | --- |
| Mitigasi secret gagal di perangkat | Gate 1A fail-closed; coba broker/pipe, `prctl`, hook, guard endpoint; jika tetap gagal, turunkan scope fitur baru atau hentikan sampai desain baru lolos |
| `jwt-secret` di disk membuat cookie sesi palsu tanpa password | Rotasi `OPENCODE_JWT_SECRET` tiap start lewat environment server, hapus `jwt-secret`, buang dari environment anak, uji cookie lama ditolak dan endpoint tetap 401 tanpa sesi sah |
| Agent sengaja menyerang proses lain se-UID | Tidak dilindungi; dokumentasikan batas, peringatkan build `0.3.1` di README/SECURITY/UI, gate hanya mencakup kasus uji threat model |
| Shell, job, atau terminal terintegrasi membaca secret lewat environment atau `/proc` | Spike di perangkat, penyaringan spawn PTY lewat preload/hook, sanitasi environment, `prctl`, broker, dan dokumentasi risiko sisa |
| `git-credential-endpoint.json` berisi URL dan secret untuk kredensial Git terkelola | Inventaris file, dokumentasikan cakupan aksesnya dari spike, kecualikan dari backup/log/diagnostik |
| API key atau konfigurasi rahasia di HOME terbaca karena UID sama | Anggap dapat dibaca agent sampai ada broker atau isolasi lebih kuat |
| Permission OpenCode disetujui sendiri memakai password yang bocor | Uji endpoint `permission/.../reply` dan pastikan secret tidak sampai ke shell |
| Cookie preview terbawa karena cookie tidak per-port | Profil WebView/cookie store terpisah; fallback origin host loopback berbeda; tahan preview jika tidak ada isolasi yang lolos |
| Port preview loopback dapat diakses aplikasi lain di perangkat | Default bind ke `127.0.0.1`, peringatan untuk bind `0.0.0.0`, dokumentasikan preview tanpa autentikasi default |
| `ProcessExecutor` menyapu job saat server stop/restart | Perluas wrapper `/system/bin/setsid -w` yang ada dengan registry PGID, token, dan start time; cleanup sesuai scope |
| Proses lepas dari process group lewat `setsid` atau double-fork | Token ownership, pemindaian `/proc`, uji `tmux`/npm/Python, doctor, dan dokumentasi batas tanpa root/cgroup |
| Phantom process Android 12+ melewati batas 32 | Anggaran proses, doctor, batas job, uji workload bersamaan |
| Paket Termux upstream hilang | Mirror `.deb` ke release sendiri dengan checksum dan metadata lisensi |
| Kewajiban source lisensi GPL tidak terpenuhi | Mirror juga menyediakan source atau jalur resmi source pada release yang sama; metadata lisensi saja tidak cukup |
| Symlink provider membocorkan data privat | Validasi canonical path dan test symlink keluar root |
| Instrumentation test menghapus data utama | Package test terisolasi atau `applicationIdSuffix` |
| Pack Termux bentrok dengan path, library, atau update core | Spike prefix/overlay dan validasi kompatibilitas sebelum skema dibekukan; fallback self-contained, bundel ulang, atau tolak pack |
| Backup membawa file sensitif atau menimpa workspace | Exclusion default, arsip dengan manifest, staging, validasi hash dan symlink, konfirmasi |
| Token di `.git/config` ikut backup | Deteksi URL remote bertoken dan file sensitif lain; beri peringatan atau redaksi sebelum backup |
| Backup kehilangan executable bit atau symlink | Arsip tunggal dengan manifest dan mode file; restore staging dan swap atomik |
| Native addon npm atau C-extension Python tidak kompatibel Bionic | Batas dukungan eksplisit, deteksi doctor, dan Build Pack opsional hanya setelah spike lolos |
| Preview proyek mendapat akses host bridge | Profil/origin terisolasi dan test cookie serta bridge; fallback origin loopback diuji silang |
| OEM membunuh job background | Doctor baterai, peringatan jelas, foreground service, dan pengujian perangkat |
| `targetSdk=28` dan verifikasi developer membatasi distribusi | Tetap sideload, tinjau targetSdk terpisah, daftarkan package melalui developer verification sebelum 2027, dokumentasikan advanced flow |
| Update core merusak pack | Pack di luar core, kompatibilitas terdeklarasi, dan rollback |

## Langkah pertama saat implementasi

Tahap 1A sudah dimulai. Peringatan build `0.3.1` sudah ditambahkan ke README, SECURITY, dan UI (Welcome serta Settings), dan prompt terminal kini berada di akhir `.bashrc` serta menghormati `POCKET_NO_PROMPT`. Berikutnya siapkan perangkat arm64 lalu jalankan spike di perangkat Android asli: rotasi `OPENCODE_JWT_SECRET`, penghapusan `jwt-secret`, penolakan cookie palsu, cakupan `git-credential-endpoint.json`, kebocoran lewat terminal terintegrasi/`/api/shell`/`/proc`, permission OpenCode, phantom process, dan process ownership. Catat hasil dan keputusan gate sebelum menambah fitur baru yang bergantung pada shell. Tahap 1B boleh berjalan paralel selama tidak menambah job manager, pack manager, atau fitur shell baru: instrumentation dengan package terisolasi, mirror paket Termux beserta source yang diwajibkan lisensi, Bash/PATH, doctor, dan baseline metrik. Jangan menyentuh pack manager sebelum gate 1A lulus.
