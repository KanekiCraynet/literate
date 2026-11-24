package com.literate.novel.data

/**
 * Built-in Bahasa Indonesia chapter content for featured novels that are not hosted
 * on SakuraNovel (plus offline fallback for the 4 SakuraNovel-linked featured novels),
 * ensuring every single novel in LITERATE can be read immediately.
 */
object LocalNovelChapters {

    fun getChapterContent(novelId: String, chapterNumber: Int): String? {
        return chaptersByNovel[novelId]?.get(chapterNumber)
    }

    private val chaptersByNovel: Map<String, Map<Int, String>> = mapOf(
        "reverend" to mapOf(
            1 to """
                “Fang Yuan, serahkan Spring Autumn Cicada dengan tenang, maka kami akan memberimu kematian yang cepat!”

                “Benar, iblis tua! Tanganmu telah berlumuran darah ribuan kultivator dari jalan lurus. Hari ini adalah akhir dari riwayatmu!”

                Di puncak Gunung Qing Mao yang diselimuti kabut merah darah, Fang Yuan berdiri tegak dengan jubah hitam yang robek di sana-sini. Rambut panjangnya berkibar ditiup angin dingin, sementara darah menetes pelan dari sudut bibirnya. Di hadapannya, para tetua dari berbagai klan besar mengepung dengan aura membunuh yang menyesakkan dada.

                Namun alih-alih gentar, sudut bibir Fang Yuan justru terangkat membentuk senyuman dingin yang tenang.

                “Lima ratus tahun…” gumamnya pelan. “Lima ratus tahun aku mengembara di lima wilayah, menapaki jalur darah, dan akhirnya berhasil menyempurnakan Gu Peringkat Enam ini. Apakah kalian benar-benar mengira aku akan menyerahkannya begitu saja?”

                Cahaya hijau zamrud perlahan berpendar dari dadanya. Seekor jangkrik bercahaya keemasan dengan sayap bagai daun musim semi dan musim gugur muncul di dalam lautan kesadarannya. Spring Autumn Cicada — Gu legendaris yang mampu memutar balik arus Sungai Waktu.

                “Jika aku gagal hari ini, biarlah tubuh ini hancur bersama kalian. Tetapi jika aku berhasil… aku akan memulai segalanya dari awal, dengan ingatan lima ratus tahun di tanganku!”

                Ledakan cahaya hijau menyelimuti puncak gunung. Waktu bergetar, lalu berbalik dengan kecepatan yang tak terbayangkan. Ketika Fang Yuan membuka matanya kembali, bau tinta dan kayu hangat menyambutnya—ia kembali menjadi pemuda lima belas tahun di dalam paviliun Klan Gu Yue.
            """.trimIndent(),
            2 to """
                Sinar matahari pagi menembus celah jendela kayu, menerangi telapak tangan yang terasa begitu muda dan mulus—tanpa bekas luka, tanpa kapalan dari pertempuran ratusan tahun.

                Fang Yuan menarik napas panjang. Jantungnya berdetak stabil. Ia merasakan keberadaan Spring Autumn Cicada yang kini tertidur lelap di dalam kesadarannya, nyaris kehabisan tenaga setelah membawanya menembus Sungai Waktu lima ratus tahun ke belakang.

                “Upacara Kebangkitan Aperture tinggal beberapa hari lagi,” pikir Fang Yuan sambil melangkah ke tepi jendela. Di luar, para pemuda Klan Gu Yue berlalu-lalang dengan wajah penuh harap, termasuk adik kembarnya, Fang Zheng, yang dikenal selalu berada di bawah bayang-bayangnya.

                Dalam kehidupan sebelumnya, bakat Fang Yuan ternyata hanya Kelas C, sementara Fang Zheng mengejutkan seluruh klan dengan bakat Kelas A. Sejak hari itu, perlakuan paman dan bibinya berubah drastis. Ia disingkirkan, dihina, dan dipaksa berjuang dari dasar.

                “Namun kali ini berbeda,” gumam Fang Yuan dengan tatapan sedalam jurang. “Bakat hanyalah titik awal. Pengetahuan tentang masa depan, rahasia Warisan Bunga Anggur, dan setiap celah di Gunung Qing Mao ada di dalam kepalaku.”

                Ia merapikan jubahnya dan melangkah keluar kamar. Langkah pertamanya untuk menaklukkan takdir baru saja dimulai.
            """.trimIndent(),
            3 to """
                Di halaman pelatihan Klan Gu Yue, para remaja berkumpul sambil memperbincangkan siapa yang akan menjadi bintang baru pada Upacara Kebangkitan nanti.

                “Lihat, itu Fang Yuan! Si jenius puisi kita akhirnya keluar dari kamarnya,” seru seorang pemuda berjubah biru dengan nada mengejek tipis. Namanya Gu Yue Mo Bei, cucu dari salah satu tetua berpengaruh di klan.

                Fang Yuan melirik sekilas tanpa sedikit pun perubahan ekspresi. Di mata seorang iblis tua yang telah hidup lima ratus tahun, provokasi anak belasan tahun tak ubahnya suara angin lewat.

                “Jika kau punya waktu untuk mengomentari orang lain, lebih baik kau gunakan untuk melatih dasar-dasarmu,” ujar Fang Yuan datar sebelum melangkah melewati mereka menuju perpustakaan klan.

                Langkahnya ringan namun pasti. Ia tidak berniat membuang tenaga untuk pertengkaran kekanak-kanakan. Tujuannya hari ini jelas: mengumpulkan batu purba secukupnya sebelum upacara dimulai dan mempersiapkan langkah diam-diam menuju gua rahasia di lereng belakang gunung.

                Di dunia di mana kekuatan menentukan segalanya, perasaan hanyalah beban—dan Fang Yuan telah lama melepaskan semua beban itu.
            """.trimIndent()
        ),
        "mechanic" to mapOf(
            1 to """
                Ruangan itu gelap, pengap, dan berbau ozon serta besi berkarat.

                Han Xiao mengerjapkan matanya. Hal terakhir yang ia ingat adalah duduk di depan layar monitor, menyelesaikan pesanan power-leveling untuk akun pelanggan di game galaksi terbesar sepanjang masa, *Star Sea*. Namun kini, rasa dingin lantai logam menembus punggungnya, dan pergelangan tangannya terasa berat.

                Sebuah panel antarmuka biru transparan berkedip pelan di sudut pandangnya.

                `[Sistem Teraktivasi]`
                `[Identitas: Subjek Eksperimen #0 — Organisasi Germinal]`
                `[Waktu Galaksi: 1 Tahun Sebelum Peluncuran Versi 1.0]`

                “Tunggu dulu…” Han Xiao bangkit perlahan dan menatap bayangannya di kaca tabung eksperimen yang retak. Wajah itu bukan wajahnya di dunia nyata. Itu adalah wajah seorang pemuda kurus dengan bekas suntikan di leher.

                “Aku masuk ke dalam *Star Sea*… bukan sebagai Player, melainkan sebagai NPC di markas Organisasi Germinal?!”

                Jantungnya berdegup kencang. Sebagai pemain veteran yang hafal setiap alur cerita dan rahasia versi 1.0 hingga 5.0, Han Xiao tahu persis apa yang terjadi pada pangkalan eksperimen Valkyrie ini: tidak lama lagi, eksperimen cuci otak akan dimulai, dan seluruh subjek yang gagal akan dimusnahkan tanpa sisa.

                Ia harus kabur. Dan beruntung baginya, profesi terkuat yang paling ia kuasai di kehidupan sebelumnya adalah Mekanik.
            """.trimIndent(),
            2 to """
                Pintu besi ruang tahanan berderit terbuka. Seorang peneliti berjas putih masuk bersama dua penjaga bersenjata senapan pulsa.

                “Subjek Nol, kau terpilih untuk pengujian sinkronisasi hari ini. Ikut kami,” ucap peneliti itu dengan suara dingin tanpa emosi.

                Han Xiao menundukkan kepala, menyembunyikan kilatan tajam di matanya. Di balik lengan bajunya, ia telah menyembunyikan potongan kawat tembaga dan baut kecil yang ia kumpulkan dari ranjang besi semalam.

                Sambil berjalan menyusuri koridor laboratorium yang dingin, matanya memindai setiap kamera pengawas, kunci kartu magnetik, dan rak peralatan di bengkel mekanik yang mereka lewati.

                `[Keahlian Pasif Terbuka: Perakitan Dasar Lv.1]`
                `[Poin Pengalaman Tersedia: 150 EXP]`

                “Bagus, panel karakterku masih berfungsi seperti milik Player!” batin Han Xiao lega. Artinya ia bisa menaikkan level, membuka cetak biru senjata, dan bahkan nantinya memberikan *quest* kepada jutaan Player yang akan turun ke Planet Aquamarine setahun lagi.

                Begitu peneliti itu lengah saat memeriksa panel data, tangan Han Xiao bergerak secepat kilat. Sebuah korsleting kecil memadamkan lampu koridor—dan kesempatan melarikan diri pun terbuka lebar.
            """.trimIndent(),
            3 to """
                Sirine merah meraung-raung di seluruh pangkalan bawah tanah Organisasi Germinal.

                Han Xiao berlari menyusuri saluran ventilasi sempit sambil menggenggam pistol rakitan sederhana yang baru saja ia susun dari komponen suku cadang di ruang bengkel. Meski bentuknya kasar, daya tembaknya cukup untuk melumpuhkan penjaga kelas bawah.

                “Subjek Nol kabur ke sektor B! Tutup semua gerbang baja!” teriak suara dari pengeras suara.

                “Sektor B punya jalur pembuangan limbah tua yang mengarah langsung ke hutan pinggiran,” gumam Han Xiao, mengingat peta *dungeon* pemula yang dulu sering ia selesaikan dalam lima menit.

                Dua penjaga muncul di ujung lorong. Han Xiao tidak panik. Ia melemparkan tabung pendingin yang telah ia modifikasi menjadi granat asap dadakan. Kabut putih pekat langsung memenuhi lorong, diikuti dua tembakan akurat yang menjatuhkan senapan mereka.

                Beberapa menit kemudian, angin malam yang sejuk menerpa wajahnya. Di atas sana, langit Planet Aquamarine bertabur bintang yang asing namun familier.

                “Organisasi Germinal… ini baru permulaan. Tunggu sampai para Player datang dan aku membangun faksiku sendiri.”
            """.trimIndent()
        ),
        "magus" to mapOf(
            1 to """
                Rasa dingin menusuk tulang menyadarkan Leylin dari kegelapan panjang.

                Ketika kelopak matanya terbuka, langit-langit kayu tua dengan ukiran lambang keluarga bangsawan terlihat samar di balik cahaya lilin. Aroma obat herbal yang menyengat tercium kuat.

                “Tuan Muda Leylin sudah siuman!” seru seorang pelayan dengan suara gemetar lega.

                Namun di dalam benak Leylin, dua arus ingatan bertabrakan dengan hebat: ingatan seorang ilmuwan cerdas dari dunia futuristik yang tewas dalam ledakan laboratorium, dan ingatan seorang bangsawan muda dari Kerajaan Poolfield bernama Leylin Farlier yang sedang dalam perjalanan menuju Akademi Magus.

                Tiba-tiba, suara mekanis dingin bergema jelas di dalam kesadarannya.

                `[A.I. Chip Terdeteksi. Sinkronisasi dengan jiwa inang selesai.]`
                `[Memindai kondisi tubuh: Kekuatan 0.7 | Kelincahan 0.8 | Vitalitas 0.9 | Kekuatan Spiritual 1.1]`

                Mata Leylin menyipit tenang. Alih-alih terkejut, rasa dingin dan kalkulatif seorang peneliti langsung mengambil alih.

                “A.I. Chip ikut terbawa ke dunia ini… Dunia para Magus dengan hukum sihir, garis keturunan kuno, dan rahasia keabadian.”

                Ia mengepalkan tangannya perlahan. “Dengan A.I. Chip di sisiku, tidak ada hukum alam di dunia ini yang tidak bisa kuanalisis dan kutaklukkan.”
            """.trimIndent(),
            2 to """
                Kereta kuda berderak melintasi jalan berbatu menuju pelabuhan tempat kapal udara para Magus berlabuh. Di dalam kereta, Leylin duduk bersila dengan mata terpejam, menguji kemampuan A.I. Chip.

                “A.I. Chip, pindai teknik meditasi dasar yang diberikan oleh keluarga Farlier.”

                `[Memindai... Teknik Meditasi Dasar Tingkat Rendah terdeteksi. Tingkat efisiensi: 31%. Ditemukan 14 cacat jalur energi yang dapat menghambat peningkatan Kekuatan Spiritual.]`

                Senyum tipis muncul di wajah Leylin. Di dunia ini, para penyihir harus menghabiskan puluhan tahun hanya untuk menyempurnakan satu rune meditasi dengan metode coba-coba yang berbahaya. Namun baginya, A.I. Chip mampu mensimulasikan ribuan kemungkinan dalam hitungan detik.

                “Mulai tugas optimasi. Perbaiki seluruh cacat jalur energi pada teknik meditasi ini.”

                `[Tugas dimulai. Estimasi waktu selesai: 4 jam 12 menit.]`

                Leylin membuka matanya dan menatap keluar jendela, ke arah menara batu hitam yang menjulang di kejauhan. Di sanalah para calon Magus dari seluruh benua akan diseleksi—dan hanya yang paling cerdas serta kejam yang mampu bertahan hidup.
            """.trimIndent(),
            3 to """
                Hutan Tulang Abyssal diselimuti kabut kelabu yang tak pernah hilang sepanjang tahun. Pepohonan raksasa berwarna pucat menjulang bagai tulang belulang makhluk purba, menyembunyikan menara-menara batu Akademi Abyssal Bone Forest.

                Begitu turun dari kereta bersama puluhan remaja bangsawan lainnya, aura dingin langsung menekan pundak mereka. Seorang Magus berjubah hitam dengan mata sedingin es berdiri di depan gerbang batu.

                “Selamat datang, para akolit baru,” suaranya bergema berat. “Di sini, gelar bangsawan kalian tidak ada artinya. Hanya bakat, kekuatan, dan kristal sihir yang berbicara. Yang lemah akan menjadi bahan eksperimen.”

                Beberapa remaja di samping Leylin tampak pucat pasi. Namun Leylin tetap tenang, detak jantungnya bahkan tidak meningkat sedikit pun.

                `[Peringatan A.I. Chip: Terdeteksi partikel energi gelap berkonsentrasi tinggi di udara. Direkomendasikan menjaga jarak dari entitas berjubah hitam — estimasi kekuatan 120 kali lipat inang.]`

                “Menarik,” batin Leylin. Ia melangkah maju menerima lencana akolit nomor 47 miliknya. Di dunia yang kejam ini, langkah pertama untuk hidup abadi adalah tetap hidup hari ini.
            """.trimIndent()
        ),
        "eternal" to mapOf(
            1 to """
                “Aku tidak mau mati! Aku mau hidup abadi!”

                Teriakan itu menggema di sebuah desa kecil di kaki Gunung Mao’er. Seorang pemuda kurus berusia lima belas tahun bernama Bai Xiaochun sedang memeluk erat sebatang dupa tua sambil menatap langit dengan mata berkaca-kaca.

                Sejak kedua orang tuanya meninggal dunia karena sakit saat ia masih kecil, ketakutan terbesar Bai Xiaochun di seluruh alam semesta hanyalah satu hal: mati.

                Ketika ia mendengar kabar dari para tetua desa bahwa ada para kultivator abadi yang bisa hidup ribuan tahun—bahkan selama langit dan bumi masih ada—Bai Xiaochun langsung memutuskan bahwa ia harus menjadi kultivator!

                “Kakek desa bilang, kalau aku membakar dupa peninggalan leluhur ini, seorang dewa abadi dari Sekte Aliran Roh akan datang menjemputku!” gumamnya sambil menggosok-gosok batu api dengan gugup.

                DUAR!

                Petir kecil menyambar dari langit cerah begitu asap dupa naik ke angkasa. Bai Xiaochun melompat kaget dan langsung bersembunyi di balik meja kayu.

                “Tuan Dewa! Jangan sambar aku! Aku cuma mau belajar hidup abadi!”

                Dari balik awan keemasan, seorang kultivator berjubah putih melayang turun dengan wajah datar—dan seketika mengernyit melihat bocah yang gemetar ketakutan itu.
            """.trimIndent(),
            2 to """
                Sekte Aliran Roh megah luar biasa, dengan puncak-puncak gunung yang menembus awan dan air terjun spiritual yang berkilauan seperti perak.

                Namun alih-alih ditempatkan di aula pedang yang gagah, Bai Xiaochun justru diantar ke sebuah bangunan berasap penuh wajan besi raksasa: Dapur Tungku Api!

                “Ini… tempat belajar keabadian?” tanya Bai Xiaochun dengan wajah bingung sambil menatap seorang pria gemuk berwajah ramah yang mengayunkan sendok besi raksasa.

                “Hahaha! Selamat datang, Adik Kecil! Aku Kakak Senior Zhang Si Gemuk. Di Sekte Aliran Roh, semua murid magang memulai dari sini. Kalau kau bisa menyalakan tungku roh dan memasak beras spiritual, tubuhmu akan mulai menyerap energi langit dan bumi!”

                Bai Xiaochun langsung menatap serius. “Kakak Senior, apakah memasak ini benar-benar bisa membuatku hidup abadi?”

                “Tentu saja! Asal kau rajin berlatih teknik Pengendalian Qi dan tidak membuat wajan meledak!”

                Mendengar kata “hidup abadi”, mata Bai Xiaochun berbinar-binar. Ia langsung mengenakan celemek dan berjanji dalam hati akan menjadi murid paling rajin—dan paling hati-hati—di seluruh sekte.
            """.trimIndent(),
            3 to """
                Tiga bulan di Dapur Tungku Api ternyata tidak hanya membuat Bai Xiaochun mahir memasak, tetapi juga membuatnya menyadari satu hal penting: sebuah wajan kura-kura hitam misterius yang ia bawa dari desa ternyata mampu menyempurnakan benda-benda spiritual!

                Malam itu, dengan pintu kamar terkunci rapat dan selimut digantung di jendela agar tidak ada yang mengintip, Bai Xiaochun memasukkan sebatang kayu biasa ke bawah wajan hitam tersebut.

                Sebuah pola perak berkilau muncul di permukaan wajan, lalu memancarkan aura spiritual yang hangat dan menenangkan.

                “Luar biasa! Ini… penyempurnaan tingkat satu!” bisik Bai Xiaochun kegirangan, meski ia langsung menutup mulutnya sendiri karena takut terdengar orang lain.

                “Kalau aku punya senjata pelindung tingkat tinggi, baju zirah berlapis-lapis, dan pil penyembuh segudang, pasti tidak ada yang bisa melukaiku!”

                Dengan semangat membara demi umur panjang, Bai Xiaochun mulai berlatih jurus dasar Sekte Aliran Roh sepanjang malam—tanpa sadar bahwa kekacauan kocak yang akan ia ciptakan kelak akan membuat seluruh sekte geleng-geleng kepala.
            """.trimIndent()
        ),
        "sololeveling" to mapOf(
            1 to """
                “Hei, Jin-Woo juga ikut raid hari ini? Berarti dungeon kali ini pasti aman!”

                Kalimat itu kembali terdengar di telinga Sung Jin-Woo sambil ia mengenakan jaket usangnya di depan gerbang portal biru yang berdenyut di tengah kota Seoul.

                Ia hanya tersenyum tipis. Julukan “Senjata Terlemah Umat Manusia” sudah terlalu lama melekat padanya. Sebagai Hunter Rank-E dengan kemampuan fisik nyaris setara manusia biasa, kehadirannya dalam tim ekspedisi selalu dianggap sebagai pertanda bahwa dungeon tersebut berperingkat sangat rendah.

                Namun Jin-Woo tidak punya pilihan lain. Biaya rumah sakit ibunya dan biaya sekolah adiknya, Jin-Ah, terus menumpuk setiap bulan. Selama masih ada Gate yang bisa ia masuki, ia akan tetap menggenggam belati murahan dan melangkah masuk.

                “Ayo semuanya, kita mulai!” seru Pemimpin Tim Song Chi-Yul.

                Tujuh belas Hunter melangkah menembus cahaya biru Gate. Awalnya, semuanya berjalan seperti raid Rank-D biasa—beberapa goblin berhasil dilumpuhkan dengan mudah. Hingga di ujung gua yang gelap, mereka menemukan sesuatu yang belum pernah mereka lihat sebelumnya.

                Sebuah terowongan batu raksasa yang mengarah ke dalam dungeon kedua. Sebuah *Double Dungeon*.
            """.trimIndent(),
            2 to """
                Di balik pintu batu raksasa itu terbentang sebuah kuil megah yang dipenuhi patung-patung kesatria bersenjata tombak dan pedang. Di ujung ruangan, di atas singgasana batu, duduk sebuah patung dewa raksasa setinggi puluhan meter.

                BRAAAK!

                Pintu batu di belakang mereka tiba-tiba menutup dengan sendirinya.

                “A-apa yang terjadi?!” teriak salah satu Hunter panik.

                Tepat di saat itu, mata patung dewa raksasa itu bergerak—menatap langsung ke arah mereka. Sinar merah menyilaukan menyapu ruangan dalam sekejap, memusnahkan siapa pun yang berdiri terlalu tinggi.

                “Tunduk! Semuanya tiarap ke lantai!” teriak Jin-Woo, yang entah bagaimana merasakan hawa membunuh sepersekian detik lebih cepat dari yang lain.

                Ia menatap prasasti kuno yang terukir di dinding kuil. Tiga perintah tertulis jelas di sana:
                *Pertama, sembahlah Tuhan.*
                *Kedua, pujilah Tuhan.*
                *Ketiga, buktikan imanmu.*

                Satu demi satu rekan timnya gugur atau melarikan diri saat pintu terbuka di detik terakhir. Dengan tubuh penuh luka dan satu kaki terluka parah, Sung Jin-Woo memilih tetap tinggal di altar agar yang lain bisa selamat.
            """.trimIndent(),
            3 to """
                Pedang dan tombak para patung batu menghujam ke arah altar. Rasa sakit yang tak tertahankan menjalar di seluruh tubuh Jin-Woo. Pandangannya mulai menggelap.

                “Jadi… semuanya berakhir di sini?” pikirnya lirih, membayangkan wajah ibu dan adiknya. “Jika saja aku diberi satu kesempatan lagi…”

                Tiba-tiba, waktu seolah berhenti. Sebuah jendela biru bercahaya muncul tepat di depan matanya.

                `[Anda telah memenuhi seluruh syarat Quest Rahasia: Keberanian Si Lemah.]`
                `[Anda telah memperoleh hak untuk menjadi seorang ‘Player’. Apakah Anda akan menerimanya?]`
                `[YA / TIDAK]`

                Waktu hitung mundur berdetak cepat: *0.02 detik tersisa.*

                “Ya… aku menerimanya!”

                Cahaya putih menyilaukan memeluk tubuhnya. Ketika Sung Jin-Woo terbangun kembali di ranjang rumah sakit tiga hari kemudian, seluruh lukanya telah lenyap tanpa bekas—dan jendela Sistem berwarna biru masih melayang jelas di hadapannya.

                `[Selamat datang, Player.]`

                Era baru sang Raja Bayangan baru saja dimulai.
            """.trimIndent()
        ),
        "tcf" to mapOf(
            1 to """
                Ketika Kim Rok Soo membuka matanya, langit-langit kamar yang mewah dengan tirai sutra merah marun menyambut pandangannya. Tidak ada lagi suara bising kota Seoul maupun tumpukan berkas di mejanya.

                Ia melangkah menuju cermin besar berbingkai emas—dan terdiam.

                Seorang pemuda tampan berambut merah menyala dengan tatapan malas menatap balik dirinya.

                “Cale Henituse…” gumamnya pelan.

                Ia langsung mengenali nama itu. Semalam, sebelum tertidur, ia sedang membaca lima volume pertama novel fantasi berjudul *The Birth of a Hero*. Dan Cale Henituse adalah bangsawan pembuat onar—si “Sampah Keluarga Count”—yang di bab awal dipukuli habis-habisan oleh tokoh utama, Choi Han, dan kemudian hidup menderita saat perang melanda benua.

                “Tunggu dulu,” pikir Cale sambil menatap sekantong koin emas di atas meja riasnya. “Aku sekarang putra sulung keluarga Count yang sangat kaya raya. Kalau aku tidak mencari masalah dengan Choi Han, menghindari semua konflik perang, dan mengumpulkan beberapa kekuatan kuno untuk melindungi diri…”

                Senyum puas mengembang di wajahnya.

                “Aku bisa hidup santai sebagai orang kaya yang malas seumur hidup!”
            """.trimIndent(),
            2 to """
                Untuk mewujudkan kehidupan santai tanpa gangguan, Cale Henituse menyusun rencana pertamanya dengan sangat rapi: mendapatkan *Indestructible Shield*—sebuah Kekuatan Kuno yang tersembunyi di bawah pohon pemakan manusia di pinggiran wilayah Henituse.

                Dengan membawa sekeranjang roti hangat dari toko roti terbaik di kota, Cale berjalan santai di bawah langit sore yang cerah. Di belakangnya, pelayan pribadinya, Ron, mengikuti dengan senyuman ramah yang anehnya selalu membuat bulu kuduk Cale berdiri.

                “Tuan Muda, apakah Anda yakin ingin berjalan sendirian hingga ke bukit selatan?” tanya Ron lembut.

                “Ya, aku hanya ingin menghirup udara segar. Kau tunggu saja di kereta,” jawab Cale tenang, berusaha menyembunyikan fakta bahwa ia tahu Ron sebenarnya adalah pembunuh bayaran legendaris.

                Begitu tiba di depan pohon tua berlubang di puncak bukit, Cale melemparkan roti hangat ke dalam lubang tersebut sesuai petunjuk di novel. Suara lirih yang lapar terdengar di benaknya, lalu cahaya perak lembut melingkari jantungnya.

                Kekuatan Kuno pertamanya—Perisai Tak Terhancurkan—kini resmi menjadi miliknya.
            """.trimIndent(),
            3 to """
                Malam turun di Kota Western. Cale duduk santai di kedai minum milik Billos sambil menikmati jus lemon dingin—bukan anggur, yang langsung membuat para pelayan terkejut karena kebiasaan minum sang Tuan Muda tiba-tiba berubah.

                Di luar gerbang kota, sosok pemuda berambut hitam dengan pakaian compang-camping dan aura kelam baru saja tiba setelah kehilangan seluruh penduduk Desa Harris. Dialah Choi Han, sang pendekar pedang yang menjadi poros utama cerita.

                “Aku hanya perlu memberinya makanan hangat, tempat tinggal yang layak, dan membiarkannya pergi menuju ibu kota sesuai alur novel,” gumam Cale dalam hati. “Dengan begitu, aku aman dan tidak akan pernah dipukuli!”

                Namun ketika Cale menyerahkan kantong makanan dan menawarkan bantuan tanpa meminta imbalan sedikit pun, tatapan Choi Han yang semula penuh amarah perlahan melunak—berubah menjadi rasa hormat yang mendalam.

                “Tuan Muda Cale… Anda orang yang sangat baik.”

                Cale hanya mengernyit bingung. *Tunggu, kenapa dia malah ingin mengikutiku?! Aku cuma mau rebahan dengan tenang!*
            """.trimIndent()
        ),
        "tne" to mapOf(
            1 to """
                Kim Hajin menatap layar laptopnya yang tiba-tiba berubah menjadi gelap gulita, lalu menyala kembali dengan satu baris pesan surel misterius:

                *“Apakah kau ingin melihat dunia yang kau tulis hidup di depan matamu?”*

                Sebelum sempat menekan tombol batal, rasa kantuk luar biasa menyergapnya. Ketika ia kembali membuka mata, ia sudah berada di sebuah kamar asrama modern yang asing dengan seragam Akademi Cube tergantung rapi di lemari.

                Di atas meja belajar, sebuah kartu identitas tergeletak jelas: **Kim Hajin — Kadet Peringkat 932**.

                “Aku… masuk ke dalam novel yang kutulis sendiri?” gumamnya tak percaya.

                Yang lebih parah lagi, ia bukan masuk sebagai tokoh utama Kim Suho yang memiliki bakat pedang tingkat dewa, bukan pula sebagai salah satu pahlawan utama. Ia adalah karakter figuran tak bernama yang bahkan tidak pernah mendapat satu paragraf deskripsi pun di dalam draf aslinya!

                Namun sesaat kemudian, sebuah laptop tipis muncul di pangkuannya—*Laptop Pengaturan*—lengkap dengan catatan aneh yang bukan tulisannya:

                *“Selamat datang. Beberapa bagian cerita telah kuubah agar lebih menarik. Bertahanlah.”*
            """.trimIndent(),
            2 to """
                Akademi Cube adalah pulau buatan raksasa di tengah lautan, tempat para calon Pahlawan dari seluruh dunia dilatih untuk menghadapi ancaman Djinn dan monster dari Menara.

                Di aula utama yang megah, ribuan kadet baru berdiri dalam barisan rapi. Dari kejauhan, Kim Hajin bisa melihat langsung karakter-karakter yang dulu hanya hidup di dalam imajinasinya: Kim Suho dengan aura cerahnya, Chae Nayun si pewaris guild besar, dan Yoo Yeonha yang cerdas serta penuh perhitungan.

                “Kalau alur ceritanya telah diubah oleh Co-Author misterius itu, berarti bahaya bisa muncul kapan saja,” pikir Hajin sambil mengecek statistik tubuhnya di jam pintar.

                Kekuatan fisiknya rendah, mana-nya pas-pasan. Bertarung dengan pedang jarak dekat jelas bunuh diri.

                “Kalau begitu, aku akan memilih senjata yang paling jarang digunakan para Pahlawan di dunia ini…”

                Matanya tertuju pada rak senjata api di ruang latihan. Dengan Bakat bawaan *Observasi dan Membidik* serta *Poin SP* yang bisa ia gunakan untuk memodifikasi pengaturan senjatanya, sebuah pistol Desert Eagle di tangannya terasa jauh lebih mematikan daripada pedang mana pun.
            """.trimIndent(),
            3 to """
                Tes penempatan praktis dimulai di hutan simulasi. Para kadet diminta menghadapi monster tiruan untuk menentukan peringkat awal mereka.

                Ketika sekelompok monster beruang baja mengepung seorang kadet yang terluka, Kim Hajin sudah mengambil posisi di atas dahan pohon tinggi sejauh dua ratus meter. Napasnya tenang, matanya menyipit mengikuti garis lintasan peluru mana yang tergambar jelas di pandangannya.

                *DOR! DOR!*

                Dua peluru berlapis energi sihir melesat menembus titik lemah tepat di celah zirah leher monster tersebut dalam sekejap.

                Di ruang kendali, para instruktur yang memantau layar langsung terdiam.

                “Siapa kadet itu? Akurasi tembakannya nyaris sempurna di jarak dua ratus meter!”

                Sementara itu, di atas pohon, Kim Hajin menurunkan pistolnya dan menghela napas panjang. Ia tidak berniat mencuri sorotan tokoh utama—ia hanya ingin cukup kuat untuk bertahan hidup sampai cerita ini berakhir dan menemukan jalan pulang.
            """.trimIndent()
        ),
        "ri_xianni" to mapOf(
            1 to """
                Angin musim gugur bertiup dingin melintasi desa pegunungan yang sunyi. Di depan rumah kayu sederhana, Wang Lin—pemuda berusia lima belas tahun—menatap wajah ayah dan ibunya dengan tekad yang dalam.

                “Ayah, Ibu, aku pasti akan lulus seleksi Sekte Heng Yue dan membuat kalian bangga,” ucapnya sungguh-sungguh.

                Ayahnya, seorang tukang kayu sederhana yang selalu dihormati karena kejujurannya, menepuk bahu Wang Lin dengan lembut. Di keluarga besar Wang, cabang keluarga mereka selalu dipandang sebelah mata. Kesempatan untuk diterima di Sekte Kultivasi Heng Yue adalah satu-satunya jalan untuk mengubah nasib mereka.

                Namun kenyataan di gerbang Sekte Heng Yue jauh lebih kejam dari yang ia bayangkan.

                Saat batu pengujian bakat disentuh, cahaya yang keluar begitu redup—hampir tak terlihat.

                “Bakat terlalu buruk! Tidak layak menjadi murid luar!” bentak sang penguji dingin.

                Ketika semua orang menertawakannya dan menyuruhnya pulang, Wang Lin tidak menyerah. Dengan gigi terkatup, ia memilih mendaki tebing terjal seorang diri—hingga di dasar jurang berkabut, jemarinya yang berdarah menyentuh sebuah manik batu tua yang memancarkan dingin menusuk jiwa.
            """.trimIndent(),
            2 to """
                Manik batu misterius itu ternyata bukan benda biasa. Ketika embun pagi menetes ke permukaannya, ia menyerap energi spiritual dari langit dan bumi, mengubah air biasa menjadi embun roh yang murni.

                Dengan tekad baja, Wang Lin akhirnya diterima sebagai murid pekerja di Sekte Heng Yue. Hari-harinya dipenuhi pekerjaan berat menimba air dan membelah kayu, sementara para murid dalam menatapnya dengan pandangan meremehkan.

                Namun setiap malam ketika seluruh gunung tertidur lelap, Wang Lin duduk bersila di ruang kecilnya, meminum setetes embun dari Manik Penentang Langit dan melatih teknik pernapasan dasar.

                Sedikit demi sedikit, jalur meridiannya yang semula sempit mulai terbuka.

                “Jika langit tidak memberiku bakat, maka aku sendiri yang akan menentang langit,” bisik Wang Lin dengan tatapan tenang namun tak tergoyahkan.
            """.trimIndent(),
            3 to """
                Di dalam ruang mimpi yang tercipta oleh Manik Penentang Langit, waktu mengalir jauh lebih lambat dibandingkan dunia luar. Di sanalah Wang Lin bertemu dengan sosok jiwa kuno, Si Tu Nan, yang terperangkap selama ribuan tahun.

                “Bocah, bakatmu memang biasa saja, tetapi ketekunan dan hatimu cukup keras untuk berjalan di jalur keabadian yang sunyi,” ujar suara tua itu sambil tertawa pelan.

                Hari demi hari berlalu, dan kekuatan Wang Lin melonjak diam-diam tanpa diketahui siapa pun di Sekte Heng Yue. Namun badai besar perlahan mendekat ke arah desa tempat orang tuanya tinggal—sebuah tragedi yang kelak akan menempanya menjadi kultivator paling ditakuti di seluruh alam semesta.

                Jalan keabadian bukan untuk mereka yang lemah. Dan Wang Lin telah melangkah terlalu jauh untuk berbalik arah.
            """.trimIndent()
        ),
        // Offline fallbacks for the 4 SakuraNovel-linked featured novels (when no internet & uncached)
        "lotm" to mapOf(
            1 to """
                Sakit sekali! Kepalanya terasa berdenyut hebat seolah baru saja dipukul dengan tongkat besi.

                Zhou Mingrui membuka matanya perlahan. Cahaya bulan merah darah menembus jendela kayu tua, menyinari meja belajar yang dipenuhi buku catatan kuno dan sepucuk revolver kuningan. Sebuah luka bekas peluru telah mengering di pelipisnya—namun tubuh ini jelas bukan tubuhnya di Bumi.

                Serpihan ingatan asing mengalir deras ke dalam benaknya: Klein Moretti, lulusan sejarah Universitas Khoy, Kota Tingen, Kerajaan Loen—sebuah dunia era uap dan mesin yang menyimpan rahasia mengerikan di balik kabut malam.
            """.trimIndent(),
            2 to """
                Dengan tangan sedikit gemetar, Klein memeriksa buku harian yang terbuka di atas meja. Tinta hitam pekat menuliskan satu kalimat mengerikan berulang kali:

                *“Semua orang akan mati, termasuk aku.”*

                Di luar jendela, suara langkah kaki adiknya, Melissa, terdengar di koridor sempit apartemen mereka. Zhou Mingrui menarik napas panjang dan memutuskan satu hal: sebelum ia menemukan cara untuk pulang melalui ritual keberuntungan yang membawanya ke sini, ia harus hidup sebagai Klein Moretti dan mengungkap misteri di balik kematian pemilik tubuh ini.
            """.trimIndent(),
            3 to """
                Pertemuan dengan Kapten Dunn Smith dari pasukan rahasia Nighthawks membuka pintu menuju dunia tersembunyi para Beyonder.

                “Ada dua puluh dua jalur menuju keilahian, masing-masing dimulai dari Sequence 9,” jelas Dunn Smith dengan mata kelabu yang dalam.

                Di hadapan Klein terbentang pilihan yang akan menentukan seluruh hidupnya: jalur Seer—Sang Peramal—yang mengandalkan ramalan, intuisi spiritual, dan rahasia kabut kelabu di atas dunia nyata.
            """.trimIndent()
        ),
        "orv" to mapOf(
            1 to """
                Ada tiga cara untuk bertahan hidup di dunia yang hancur. Aku telah melupakan beberapa di antaranya, tetapi satu hal yang pasti: fakta bahwa kau yang membaca kalimat ini akan bertahan hidup.

                Kim Dokja menatap layar ponselnya di dalam gerbong kereta bawah tanah Jalur 3 Seoul. Baru saja ia membaca epilog dari web novel sepanjang 3.149 bab yang hanya dibaca oleh dirinya seorang selama sepuluh tahun terakhir.

                Tepat pukul 19.00, lampu kereta padam. Suara gemuruh mengguncang rel, dan makhluk berbulu putih melayang di udara—seorang Dokkaebi.

                “Layanan gratis sistem planet Bumi telah berakhir. Skenario utama pertama dimulai sekarang.”
            """.trimIndent()
        ),
        "rtw" to mapOf(
            1 to """
                “Yang Mulia, bangun… eksekusi penyihir akan segera dimulai!”

                Chen Yan membuka matanya dan mendapati dirinya mengenakan jubah bangsawan abad pertengahan di sebuah kota perbatasan dingin bernama Border Town. Ia kini adalah Pangeran Keempat Roland Wimbledon.

                Di alun-alun kota, seorang gadis muda bermata jernih bernama Anna sedang terikat di tiang kayu, dituduh sebagai penyihir iblis. Namun sebagai seorang insinyur mesin dari dunia modern, Roland tidak melihat kutukan—ia melihat sumber energi termal yang luar biasa untuk memulai revolusi industri!
            """.trimIndent()
        ),
        "scog" to mapOf(
            1 to """
                Di ambang kematiannya di medan perang Paradise, Seol Jihu akhirnya menyadari betapa banyak orang yang telah ia lukai karena keserakahannya di masa lalu.

                “Jika saja aku bisa kembali… aku tidak akan mengulanginya.”

                Cahaya keemasan menyelimuti jiwanya. Keinginannya tidak membawa ingatannya kembali secara utuh, melainkan mengirimkan seluruh emosi, penyesalan, dan naluri bertahannya kepada dirinya yang lebih muda di Bumi—bersama kebangkitan Mata Sembilan Warna yang mampu melihat peluang dan bahaya.
            """.trimIndent()
        )
    )
}
