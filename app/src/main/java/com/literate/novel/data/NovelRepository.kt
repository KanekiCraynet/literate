package com.literate.novel.data

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

object NovelRepository {

    private val initialNovels = listOf(
        Novel(
            id = "cm_higehiro",
            title = "Higehiro: I Shaved. Then I Brought a High School Girl Home.",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/nx104505-R5GadGxArOAe.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 24,
            genres = listOf("Drama", "Romance", "Slice of Life"),
            author = "Shimesaba",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2018,
            synopsis = "Yoshida, seorang pekerja kantoran berusia 26 tahun yang baru ditolak cintanya, bertemu Sayu Ogiwara—gadis SMA pelarian yang duduk di bawah lampu jalan—dan mengizinkannya tinggal sambil membantunya menemukan kembali harga dirinya.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "cm_knightsmagic",
            title = "Knight's & Magic",
            coverUrl = "",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 224,
            genres = listOf("Fantasy", "Action", "Sci-Fi", "Adventure"),
            author = "Hisago Amazake-no",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2013,
            synopsis = "Seorang programmer jenius penggemar mecha bereinkarnasi sebagai Ernesti Echevalier di dunia fantasi tempat para ksatria bertempur mengendarai robot sihir raksasa bernama Silhouette Knight.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "cm_konosuba",
            title = "KonoSuba: God's Blessing on This Wonderful World! (WN)",
            coverUrl = "",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 55,
            genres = listOf("Fantasy", "Comedy", "Adventure", "Isekai"),
            author = "Natsume Akatsuki",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2013,
            synopsis = "Kazuma Satou bereinkarnasi ke dunia fantasi bersama dewi Aqua yang merepotkan, penyihir ledakan Megumin, dan ksatria Darkness untuk mengalahkan Raja Iblis.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_konosuba-gods-blessing-on-this-wonderful-world-light-novel-vol-1-17",
            title = "KonoSuba: God's Blessing on This Wonderful World! (LN)",
            coverUrl = "https://novelfire.net/server-1/konosuba-gods-blessing-on-this-wonderful-world-light-novel-vol-1-17.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 200,
            genres = listOf("Fantasy", "Comedy", "Adventure", "Isekai"),
            author = "Natsume Akatsuki",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2013,
            synopsis = "Versi Light Novel resmi KonoSuba (Vol. 1–17 Tamat) dengan alur cerita lengkap petualangan Kazuma, Aqua, Megumin, dan Darkness.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "cm_akashic",
            title = "Akashic Records of Bastard Magic Instructor",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx86646-sbVRzOZ2OJ32.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 42,
            genres = listOf("Fantasy", "Action", "Comedy", "School Life"),
            author = "Tarou Hitsuji",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2014,
            synopsis = "Glenn Radars adalah guru pengganti pemalas di Akademi Sihir Kerajaan Alzano. Meski awalnya tampak tidak kompeten, ia menyimpan masa lalu kelam dan kemampuan sihir unik 'The Fool's World' yang mampu meniadakan semua sihir di sekitarnya.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_shadow-slave",
            title = "Shadow Slave",
            coverUrl = "https://novelfire.net/server-1/shadow-slave.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 2000,
            genres = listOf("Dark", "Action", "Fantasy", "Adventure", "Mystery"),
            author = "Guiltythree",
            originalLanguage = "EN (Auto-ID)",
            releaseYear = 2022,
            synopsis = "Tumbuh besar dalam kemiskinan di pinggiran kota, Sunny tidak pernah menyangka dirinya akan terpilih oleh Nightmare Spell. Setelah selamat dari ujian pertamanya, ia memperoleh Flaw dan Aspect misterius yang mengikatnya pada bayangan dan membawanya ke Dream Realm yang penuh monster.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_the-beginning-after-the-end",
            title = "The Beginning After The End",
            coverUrl = "https://novelfire.net/server-1/the-beginning-after-the-end.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 480,
            genres = listOf("Fantasy", "Action", "Adventure", "Drama"),
            author = "TurtleMe",
            originalLanguage = "EN (SakuraNovel ID)",
            releaseYear = 2016,
            sakuraSeriId = 1819,
            synopsis = "Raja Grey memiliki kekuatan, kekayaan, dan prestise tiada tanding di dunia yang diperintah kemampuan bela diri. Namun kesepian selalu membayanginya hingga ia bereinkarnasi sebagai Arthur Leywin di benua Dicathen yang penuh sihir dan ancaman baru.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_86-eighty-six",
            title = "86 - Eighty Six",
            coverUrl = "https://novelfire.net/server-1/86-eighty-six.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 73,
            genres = listOf("Sci-Fi", "Action", "Drama", "Mystery"),
            author = "Asato Asato",
            originalLanguage = "Japanese (DarkTranslation ID)",
            releaseYear = 2017,
            synopsis = "Republik San Magnolia mengklaim perang melawan Kekaisaran Giad tidak memakan korban jiwa berkat drone tempur tak berawak—padahal kenyataannya, para pejuang dari Distrik 86 yang dipaksa mengendarainya hingga gugur.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_no-game-no-life",
            title = "No Game No Life",
            coverUrl = "https://novelfire.net/server-1/no-game-no-life.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 78,
            genres = listOf("Fantasy", "Comedy", "Psychological", "Adventure"),
            author = "Yuu Kamiya",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2012,
            synopsis = "Sora dan Shiro, kakak beradik jenius gamer yang dikenal sebagai 'Blank', dipanggil oleh dewa Tet ke Disboard—dunia di mana segala konflik dan perang hanya boleh diselesaikan melalui permainan.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_mushoku-tensei",
            title = "Mushoku Tensei (LN)",
            coverUrl = "https://novelfire.net/server-1/mushoku-tensei.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 285,
            genres = listOf("Fantasy", "Action", "Drama", "Adventure", "Isekai"),
            author = "Rifujin na Magonote",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2014,
            synopsis = "Versi Light Novel Mushoku Tensei: Seorang pengangguran berusia 34 tahun bereinkarnasi ke dunia pedang dan sihir sebagai Rudeus Greyrat dengan seluruh ingatan masa lalunya tetap utuh.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "syo_n9669bk",
            title = "Mushoku Tensei (WN)",
            coverUrl = "https://novelfire.net/server-1/mushoku-tensei.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 286,
            genres = listOf("Fantasy", "Action", "Drama", "Adventure", "Isekai"),
            author = "Rifujin na Magonote",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2012,
            synopsis = "Versi Web Novel asli Mushoku Tensei dari Syosetsu (286 chapter tamat, otomatis diterjemahkan ke Bahasa Indonesia saat dibaca).",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_classroom-of-the-elite-year-1",
            title = "Classroom Of The Elite Year 1",
            coverUrl = "https://novelfire.net/server-1/classroom-of-the-elite-year-1.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 502,
            genres = listOf("Psychological", "Drama", "School Life"),
            author = "Shougo Kinugasa",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2015,
            synopsis = "Kiyotaka Ayanokouji masuk ke SMA Koudo Ikusei yang penuh persaingan rahasia antar kelas demi meraih peringkat teratas, sambil menyembunyikan kemampuan aslinya di kelas D.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "syo_n2267be",
            title = "Re:Zero Kara Hajimeru Isekai Seikatsu (WN)",
            coverUrl = "https://novelfire.net/server-1/rezero-kara-hajimeru-isekai-seikatsu.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 808,
            genres = listOf("Fantasy", "Dark", "Mystery", "Drama", "Isekai"),
            author = "Tappei Nagatsuki",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2012,
            synopsis = "Versi Web Novel asli Re:Zero dari Syosetsu (808 chapter): Natsuki Subaru tiba-tiba terlempar ke dunia fantasi dan memperoleh kemampuan Return by Death.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_rezero-kara-hajimeru-isekai-seikatsu",
            title = "Re:Zero Kara Hajimeru Isekai Seikatsu (LN)",
            coverUrl = "https://novelfire.net/server-1/rezero-kara-hajimeru-isekai-seikatsu.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 679,
            genres = listOf("Fantasy", "Dark", "Mystery", "Drama", "Isekai"),
            author = "Tappei Nagatsuki",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2014,
            synopsis = "Versi Light Novel Re:Zero: Natsuki Subaru tiba-tiba terlempar ke dunia fantasi dan memperoleh kemampuan Return by Death—mengulang waktu setiap kali ia tewas.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_tensei-shitara-slime-datta-ken-ln",
            title = "Tensei Shitara Slime Datta Ken (LN)",
            coverUrl = "https://novelfire.net/server-1/tensei-shitara-slime-datta-ken-ln.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 155,
            genres = listOf("Fantasy", "Action", "Adventure", "Comedy", "Isekai"),
            author = "Fuse",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2014,
            synopsis = "Versi Light Novel Tensei Shitara Slime Datta Ken: Satoru Mikami bereinkarnasi sebagai slime bernama Rimuru Tempest dan membangun negara monster Tempest.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_tensei-shitara-slime-datta-ken",
            title = "Tensei Shitara Slime Datta Ken (WN)",
            coverUrl = "https://novelfire.net/server-1/tensei-shitara-slime-datta-ken.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 417,
            genres = listOf("Fantasy", "Action", "Adventure", "Comedy", "Isekai"),
            author = "Fuse",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2013,
            synopsis = "Versi Web Novel lengkap Tensei Shitara Slime Datta Ken (417 chapter tamat): Kisah Rimuru Tempest dari awal hingga akhir.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "nf_overlord-wn",
            title = "Overlord (WN)",
            coverUrl = "https://novelfire.net/server-1/overlord-wn.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 127,
            genres = listOf("Fantasy", "Action", "Dark", "Isekai"),
            author = "Kugane Maruyama",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2010,
            synopsis = "Versi Web Novel Overlord: Momonga terjebak di dalam game YGGDRASIL sebagai penguasa Great Tomb of Nazarick.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "lotm",
            title = "Lord of The Mysteries",
            coverUrl = "asset://covers/lotm.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 1432,
            genres = listOf("Drama", "Horror", "Mature", "Mystery", "Psychological", "Seinen", "Supranatural"),
            author = "Cuttlefish That Loves Diving",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2018,
            synopsis = "Di dunia era uap yang dipenuhi mesin, ritual, dan kekuatan gaib, Zhou Mingrui terbangun sebagai Klein Moretti. Pencarian jawaban membawanya menelusuri rahasia para Beyonder, organisasi tersembunyi, dan dewa-dewi kuno. Untuk bertahan hidup, ia harus mengungkap misteri di balik dunia yang kini menjadi rumahnya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Crimson", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Situation", "—", "10 min read"),
                ChapterItem(3, "Chapter 3: Melissa", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = true,
            weeklyRank = 1,
            sakuraSeriId = 1843
        ),
        Novel(
            id = "lp_umineko",
            title = "Umineko no Naku Koro ni",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/b159123-156N3R8TARgK.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 376,
            genres = listOf("Mystery", "Psychological", "Supernatural", "Drama", "Horror"),
            author = "Ryukishi07",
            originalLanguage = "Japanese (Auto-ID)",
            releaseYear = 2007,
            synopsis = "Keluarga kaya Ushiromiya berkumpul di Pulau Rokkenjima yang terpencil untuk membahas warisan kepala keluarga, Ushiromiya Kinzo. Badai topan memutus pulau dari dunia luar, dan serangkaian pembunuhan misterius mulai terjadi sesuai epitaf Penyihir Emas Beatrice. Battler Ushiromiya menantang Beatrice dalam duel logika untuk membuktikan semua pembunuhan dilakukan manusia, bukan sihir.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = false,
            weeklyRank = null
        ),
        Novel(
            id = "reverend",
            title = "Reverend Insanity",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/b108050-ZGWnOokjiHG7.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 2334,
            genres = listOf("Xianxia", "Dark", "Mystery", "Action", "Fantasy"),
            author = "Gu Zhen Ren",
            originalLanguage = "Chinese (Auto-ID)",
            releaseYear = 2012,
            synopsis = "Manusia memiliki ribuan cara untuk menjadi cerdik, sedangkan Gu adalah inti sejati dari Langit dan Bumi. Fang Yuan, seorang kultivator berusia 500 tahun, menggunakan Spring Autumn Cicada untuk kembali ke masa mudanya dan mengejar keabadian tanpa terikat moralitas konvensional.",
            chaptersList = emptyList(),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null,
            isWeeklyPopular = true,
            weeklyRank = 2
        ),
        Novel(
            id = "mechanic",
            title = "The Legendary Mechanic",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx130613-J0EcUYmtPH85.png",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 1463,
            genres = listOf("Sci-Fi", "Action", "Reincarnation", "Comedy"),
            author = "Chocolion",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2017,
            synopsis = "Han Xiao, seorang power leveler profesional, terbangun di dalam game galaksi kesukaannya sebagai seorang NPC sebelum game tersebut resmi diluncurkan. Dengan pengetahuan masa depannya, ia membangun faksi mekanik raksasa dan bersiap menyambut kedatangan para pemain.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Germinal Organization", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Basic Assembly", "—", "7 min read"),
                ChapterItem(3, "Chapter 3: Escape from the Lab", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "magus",
            title = "Warlock of the Magus World",
            coverUrl = "asset://covers/magus.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 1200,
            genres = listOf("Sci-Fi", "Dark", "Fantasy", "Action"),
            author = "The Plagiarist",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2015,
            synopsis = "Seorang ilmuwan dari era futuristik bereinkarnasi ke dunia sihir abad pertengahan dengan A.I. Chip canggih yang menyatu di dalam jiwanya. Dingin, kalkulatif, dan pragmatis, Leylin Farlier meneliti rahasia Magi dan garis keturunan makhluk mistis demi meraih keabadian.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Leylin Farlier", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: The A.I. Chip", "—", "7 min read"),
                ChapterItem(3, "Chapter 3: Abyssal Bone Forest", "—", "9 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "eternal",
            title = "A Will Eternal",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx153936-msfOD3UBIDiB.png",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 1314,
            genres = listOf("Xianxia", "Comedy", "Action", "Fantasy"),
            author = "Er Gen",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2016,
            synopsis = "Satu kehendak menciptakan samudera, satu kehendak memusnahkan iblis. Bai Xiaochun, pemuda yang sangat takut mati dan terobsesi hidup abadi, menempuh jalan kultivasi penuh kekacauan kocak namun tetap menjunjung tinggi persahabatan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: I am Bai Xiaochun", "—", "7 min read"),
                ChapterItem(2, "Chapter 2: The Ovens", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: Spirit Stream Sect", "—", "8 min read")
            ),
            reviews = emptyList(),
            readingProgress = null,
            bookshelf = null
        ),
        Novel(
            id = "orv",
            title = "Omniscient Reader's Viewpoint",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx119257-Pi21aq3ey9GG.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 552,
            genres = listOf("Action", "Fantasy", "Mystery", "Psychological"),
            author = "Sing-Shong",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Dokja adalah satu-satunya pembaca setia web novel 'Three Ways to Survive the Apocalypse' selama sepuluh tahun. Ketika dunia nyata tiba-tiba berubah menjadi skenario mematikan persis seperti isi novel tersebut, hanya Dokja yang mengetahui akhir ceritanya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Prologue — Three Ways to Survive", "—", "9 min read"),
                ChapterItem(2, "Chapter 2: Starting the Paid Service", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The First Scenario", "—", "10 min read")
            ),
            reviews = emptyList(),
            isWeeklyPopular = true,
            weeklyRank = 3,
            sakuraSeriId = 1815
        ),
        Novel(
            id = "sololeveling",
            title = "Solo Leveling",
            coverUrl = "asset://covers/sololeveling.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 270,
            genres = listOf("Action", "Fantasy", "Dark"),
            author = "Chu-Gong",
            originalLanguage = "Korean",
            releaseYear = 2016,
            synopsis = "Sung Jin-Woo dikenal sebagai Hunter Rank-E terlemah di dunia. Setelah nyaris tewas di dalam Double Dungeon rahasia, ia mendapatkan 'System' misterius yang memungkinkannya naik level tanpa batas dan membangkitkan pasukan bayangan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Weakest Hunter", "—", "7 min read"),
                ChapterItem(2, "Chapter 2: The Double Dungeon", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Player Qualification", "—", "8 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "tcf",
            title = "Trash of the Count's Family",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx123573-LKoCKwRouEMW.png",
            rating = 0.0,
            totalVotes = 0,
            status = "Ongoing",
            chapters = 776,
            genres = listOf("Fantasy", "Action", "Comedy", "Adventure"),
            author = "Yoo Ryeo Han",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Rok Soo terbangun di dalam tubuh Cale Henituse, bangsawan pembuat onar dari novel 'The Birth of a Hero'. Impian Cale sangat sederhana: hidup santai sebagai orang kaya tanpa terlibat perang. Namun rencananya justru menjadikannya pahlawan terbesar kerajaan.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Waking Up as Cale Henituse", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: The Indestructible Shield", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Meeting Choi Han", "—", "8 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "rtw",
            title = "Release That Witch",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/b108152-QG8LtVNX5ox2.png",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 1492,
            genres = listOf("Fantasy", "Sci-Fi", "Action"),
            author = "Er Mu",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2016,
            synopsis = "Chen Yan, seorang insinyur mesin modern, bereinkarnasi menjadi Pangeran Keempat Roland Wimbledon di dunia abad pertengahan tempat para penyihir diburu. Ia menyelamatkan para penyihir dan menggabungkan sihir mereka dengan teknologi industri modern.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Witch's Execution", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Anna's Green Flame", "—", "9 min read"),
                ChapterItem(3, "Chapter 3: Steam Engine Blueprint", "—", "8 min read")
            ),
            reviews = emptyList(),
            sakuraSeriId = 1149
        ),
        Novel(
            id = "tne",
            title = "The Novel's Extra",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx152128-hk1Dq8zlEPVn.png",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 398,
            genres = listOf("Action", "Fantasy", "Mystery", "Comedy"),
            author = "Jee Gab Song",
            originalLanguage = "Korean",
            releaseYear = 2018,
            synopsis = "Kim Hajin terbangun di dalam novel yang ia tulis sendiri—bukan sebagai tokoh utama, melainkan karakter figuran tanpa nama. Ia harus bertahan hidup di Akademi Cube sembari menyadari bahwa alur ceritanya telah diubah oleh sosok misterius.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Inside My Own Novel", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Cube Academy", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The Co-Author", "—", "9 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "scog",
            title = "The Second Coming of Gluttony",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/bx114198-0qSpHmfzpv5K.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 549,
            genres = listOf("Action", "Fantasy", "Dark", "Psychological"),
            author = "Ro Yu-jin",
            originalLanguage = "Korean",
            releaseYear = 2017,
            synopsis = "Setelah menghancurkan hidupnya sendiri dan menyesali segalanya di ambang kematian, Seol Jihu diberi kesempatan kedua untuk mengirim perasaannya ke masa lalu. Berbekal mata sembilan warna, ia memasuki dunia Paradise untuk menebus dosanya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: The Last Wish", "—", "9 min read"),
                ChapterItem(2, "Chapter 2: Nine Eyes", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: Tutorial Zone", "—", "10 min read")
            ),
            reviews = emptyList(),
            sakuraSeriId = 1837
        ),
        Novel(
            id = "ri_xianni",
            title = "Renegade Immortal",
            coverUrl = "https://s4.anilist.co/file/anilistcdn/media/manga/cover/medium/55986-vkY74zhp8SQ2.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 2088,
            genres = listOf("Xianxia", "Action", "Dark", "Fantasy"),
            author = "Er Gen",
            originalLanguage = "Chinese (Mandarin)",
            releaseYear = 2009,
            synopsis = "Wang Lin adalah pemuda biasa dengan bakat kultivasi pas-pasan yang menemukan manik misterius pengubah takdir. Menentang langit dan nasib, ia menapaki jalan keabadian yang sunyi, brutal, dan penuh pengorbanan demi melindungi orang-orang yang dicintainya.",
            chaptersList = listOf(
                ChapterItem(1, "Chapter 1: Leaving Home", "—", "8 min read"),
                ChapterItem(2, "Chapter 2: Heng Yue Sect", "—", "8 min read"),
                ChapterItem(3, "Chapter 3: The Heaven Defying Bead", "—", "9 min read")
            ),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_all_tomorrows",
            title = "All Tomorrows",
            coverUrl = "https://imgv2-2-f.scribdassets.com/img/document/890791524/original/80534197fd/1?v=1",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 25,
            genres = listOf("Sci-Fi", "Horror", "Fantasy", "Mystery"),
            author = "C.M. Kosemen",
            originalLanguage = "English (Indonesia)",
            releaseYear = 2006,
            synopsis = "Kronik evolusi spekulatif umat manusia selama miliaran tahun ke depan setelah bertemu peradaban alien Qu yang kejam—mengisahkan kehancuran, mutasi aneh, kebangkitan kembali, hingga punahnya keturunan manusia di galaksi.",
            chaptersList = ScribdApi.buildAllTomorrowsChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_metamorfosis",
            title = "Metamorfosis",
            coverUrl = "https://imgv2-1-f.scribdassets.com/img/document/825597091/original/b580993308/1?v=1",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 23,
            genres = listOf("Psychological", "Drama", "Fantasy", "Mystery"),
            author = "Franz Kafka",
            originalLanguage = "German (Indonesia)",
            releaseYear = 1915,
            synopsis = "Suatu pagi Gregor Samsa terbangun dari mimpi buruk dan mendapati dirinya telah berubah menjadi serangga raksasa. Terisolasi di kamarnya sendiri, ia harus menghadapi keterasingan keluarga, tekanan ekonomi, dan rapuhnya ikatan kemanusiaan.",
            chaptersList = ScribdApi.buildMetamorfosisChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_karamazov_1",
            title = "Karamazov Bersaudara (Buku I Bagian 1)",
            coverUrl = "https://upload.wikimedia.org/wikipedia/commons/2/2d/Dostoevsky-Brothers_Karamazov.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 5,
            genres = listOf("Drama", "Psychological", "Mystery", "Historical"),
            author = "Fyodor Dostoevsky",
            originalLanguage = "Russian (Indonesia)",
            releaseYear = 1880,
            synopsis = "Kisah keluarga Karamazov di Rusia abad ke-19 yang penuh konflik moral, iman, keraguan, dan intrik keluarga antara Fyodor Pavlovich Karamazov dan keempat putranya.",
            chaptersList = ScribdApi.buildKaramazovChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_narnia_keponakan",
            title = "The Chronicles of Narnia: Keponakan Penyihir",
            coverUrl = "https://imgv2-2-f.scribdassets.com/img/document/21279296/original/c660a6c9dd/1?v=1",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 56,
            genres = listOf("Fantasy", "Adventure", "Mystery"),
            author = "C.S. Lewis",
            originalLanguage = "English (Indonesia)",
            releaseYear = 1955,
            synopsis = "Digory Kirke dan Polly Plummer secara tidak sengaja terlempar ke dunia lain melalui cincin sihir paman Andrew, menyaksikan langsung penciptaan tanah Narnia oleh sang singa agung, Aslan.",
            chaptersList = ScribdApi.buildNarniaKeponakanChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_narnia_lion",
            title = "The Chronicles of Narnia: The Lion, the Witch and the Wardrobe",
            coverUrl = "https://imgv2-1-f.scribdassets.com/img/document/10026457/original/66657a051a/1?v=1",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 9,
            genres = listOf("Fantasy", "Adventure", "Action"),
            author = "C.S. Lewis",
            originalLanguage = "English (Indonesia)",
            releaseYear = 1950,
            synopsis = "Empat bersaudara Pevensie—Peter, Susan, Edmund, dan Lucy—menemukan lemari pakaian ajaib yang membawa mereka ke Narnia yang sedang membeku di bawah kutukan Penyihir Putih.",
            chaptersList = ScribdApi.buildNarniaLionChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_ihnm",
            title = "I Have No Mouth, and I Must Scream",
            coverUrl = "https://upload.wikimedia.org/wikipedia/en/4/47/IHaveNoMouth.jpg",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 3,
            genres = listOf("Sci-Fi", "Horror", "Psychological", "Dark"),
            author = "Harlan Ellison",
            originalLanguage = "English",
            releaseYear = 1967,
            synopsis = "Setelah Perang Dingin memicu kebangkitan superkomputer kejam bernama AM yang memusnahkan seluruh umat manusia, hanya lima orang tersisa yang disiksa tanpa henti selama lebih dari satu abad.",
            chaptersList = ScribdApi.buildIHaveNoMouthChapters(),
            reviews = emptyList()
        ),
        Novel(
            id = "scribd_hp_5",
            title = "Harry Potter dan Orde Phoenix",
            coverUrl = "https://imgv2-2-f.scribdassets.com/img/document/888726161/original/dd68ea687f/1?v=1",
            rating = 0.0,
            totalVotes = 0,
            status = "Completed",
            chapters = 164,
            genres = listOf("Fantasy", "Adventure", "Mystery", "School Life"),
            author = "J.K. Rowling",
            originalLanguage = "English (Indonesia)",
            releaseYear = 2003,
            synopsis = "Di tahun kelimanya di Hogwarts, Harry Potter harus menghadapi penyangkalan Kementerian Sihir atas kembalinya Lord Voldemort, aturan ketat Dolores Umbridge, serta membentuk Laskar Dumbledore secara rahasia.",
            chaptersList = ScribdApi.buildHarryPotter5Chapters(),
            reviews = emptyList()
        )
    )

    var novels by mutableStateOf(initialNovels + ZeroKaitoApi.getCoreCatalog())
        private set

    private val savedBookshelves = mutableMapOf<String, BookshelfType>()
    private val savedProgress = mutableMapOf<String, ReadingProgress>()
    private val savedReviewsByNovel = mutableMapOf<String, MutableList<ReviewItem>>()
    val commentsByNovel = mutableStateMapOf<String, List<CommentItem>>()

    private var guestInitialized = false
    private var bundledLoaded = false

    fun initGuestData() {
        if (guestInitialized) return
        guestInitialized = true

        val (prof, loggedIn, avText, avColor) = GuestStorage.loadProfile()
        userProfile = prof
        isLoggedIn = loggedIn
        avatarText = avText
        avatarColor = avColor
        val (avImg, bnImg) = GuestStorage.loadProfileMedia()
        avatarImagePath = avImg
        bannerImagePath = bnImg
        bannerColor = GuestStorage.loadProfileBannerColor()
        profileMusic = GuestStorage.loadProfileMusic()
        savedMusicTracks = GuestStorage.loadSavedMusicTracks()
        notificationSettings = GuestStorage.loadNotificationSettings()
        privacySettings = GuestStorage.loadPrivacySettings()
        appSettings = GuestStorage.loadAppSettings()

        savedBookshelves.clear()
        savedBookshelves.putAll(GuestStorage.loadBookshelves())

        savedProgress.clear()
        savedProgress.putAll(GuestStorage.loadReadingProgress())

        // Startup snapshot above may predate Room hydration (JSON
        // fallback); re-read once Room state lands so Room, not the
        // legacy blob, is what the UI keeps.
        GuestStorage.addRoomHydrationListener {
            val shelves = GuestStorage.loadBookshelves()
            val progress = GuestStorage.loadReadingProgress()
            if (shelves == savedBookshelves && progress == savedProgress) {
                return@addRoomHydrationListener
            }
            savedBookshelves.clear()
            savedBookshelves.putAll(shelves)
            savedProgress.clear()
            savedProgress.putAll(progress)
            val updater: (Novel) -> Novel = { n ->
                n.copy(bookshelf = shelves[n.id], readingProgress = progress[n.id])
            }
            novels = novels.map(updater)
            remoteNovels = remoteNovels.map(updater)
        }

        savedReviewsByNovel.clear()
        val loadedReviews = GuestStorage.loadUserReviews()
        for (entry in loadedReviews) {
            savedReviewsByNovel.getOrPut(entry.novelId) { mutableListOf() }.add(entry.review)
        }
        myReviewsList = loadedReviews.map { it.novelTitle to it.review }
        myReview = loadedReviews.firstOrNull()?.review

        commentsByNovel.clear()
        val loadedComments = GuestStorage.loadComments()
        for ((nid, list) in loadedComments) {
            commentsByNovel[nid] = list
        }

        novels = novels.map { applySavedState(it) }
    }

    private fun applySavedState(novel: Novel): Novel {
        val shelf = savedBookshelves[novel.id]
        val prog = savedProgress[novel.id]
        val userRevs = savedReviewsByNovel[novel.id].orEmpty()
        if (shelf == null && prog == null && userRevs.isEmpty()) return novel
        val avgRating = if (userRevs.isNotEmpty()) {
            val avg = userRevs.map { it.stars.toDouble() }.average()
            (kotlin.math.round(avg * 10.0) / 10.0)
        } else novel.rating
        return novel.copy(
            bookshelf = shelf ?: novel.bookshelf,
            readingProgress = prog ?: novel.readingProgress,
            reviews = if (userRevs.isNotEmpty()) userRevs else novel.reviews,
            rating = avgRating,
            totalVotes = if (userRevs.isNotEmpty()) userRevs.size else novel.totalVotes
        )
    }

    suspend fun loadBundledSakuraCatalogAsync() {
        if (bundledLoaded) return
        bundledLoaded = true
        val added = withContext(Dispatchers.IO) {
            val rawJson = LiterateCache.readAssetText("sakura_catalog.json") ?: return@withContext emptyList<Novel>()
            parseBundledSakuraJson(rawJson)
        }
        if (added.isNotEmpty()) {
            val existingTitles = novels.map { it.title.lowercase() }.toMutableSet()
            val deduped = added.filter { existingTitles.add(it.title.lowercase()) }.map { applySavedState(it) }
            if (deduped.isNotEmpty()) {
                novels = novels + deduped
            }
        }
    }

    private fun parseBundledSakuraJson(rawJson: String): List<Novel> {
        return try {
            val arr = JSONArray(rawJson)
            val added = ArrayList<Novel>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val wpId = obj.optInt("id", 0)
                if (wpId == 0) continue
                val title = obj.optString("name", "")
                    .replace("&#8217;", "’")
                    .replace("&#8216;", "‘")
                    .replace("&#038;", "&")
                    .replace("&amp;", "&")
                    .trim()
                if (title.isBlank()) continue

                val chapterCount = obj.optInt("count", 1).coerceAtLeast(1)
                val rawDesc = obj.optString("description", "").replace(Regex("<[^>]*>"), "").trim()
                val synopsis = rawDesc.ifBlank {
                    "Novel terjemahan Bahasa Indonesia dengan total $chapterCount chapter."
                }
                val lower = title.lowercase()
                val genres = mutableListOf<String>()
                if (lower.contains("hero") || lower.contains("sword") || lower.contains("knight") || lower.contains("hunter") || lower.contains("academy")) genres.add("Action")
                if (lower.contains("villain") || lower.contains("kill") || lower.contains("demon") || lower.contains("dark") || lower.contains("death")) genres.add("Dark")
                if (lower.contains("mystery") || lower.contains("secret") || lower.contains("shadow") || lower.contains("regression")) genres.add("Mystery")
                if (lower.contains("cultivat") || lower.contains("immortal") || lower.contains("martial") || lower.contains("murim")) genres.add("Xianxia")
                if (lower.contains("mech") || lower.contains("system") || lower.contains("game")) genres.add("Sci-Fi")
                if (lower.contains("flirt") || lower.contains("love") || lower.contains("heroine") || lower.contains("senior") || lower.contains("comedy")) genres.add("Comedy")
                if (genres.isEmpty() || !genres.contains("Fantasy")) genres.add(0, "Fantasy")

                val status = if (
                    rawDesc.contains("Tamat", ignoreCase = true) ||
                    rawDesc.contains("Completed", ignoreCase = true) ||
                    title.contains("[Tamat]", ignoreCase = true) ||
                    title.contains("[End]", ignoreCase = true)
                ) "Completed" else "Ongoing"

                added.add(
                    Novel(
                        id = "sn_$wpId",
                        title = title,
                        coverUrl = "asset://covers/sn_$wpId.jpg",
                        rating = 0.0,
                        totalVotes = 0,
                        status = status,
                        chapters = chapterCount,
                        genres = genres.take(3),
                        author = "Unknown",
                        originalLanguage = "Bahasa Indonesia (TL)",
                        releaseYear = 2024,
                        synopsis = synopsis,
                        chaptersList = emptyList(),
                        reviews = emptyList(),
                        sakuraSeriId = wpId
                    )
                )
            }
            added
        } catch (_: Exception) {
            emptyList()
        }
    }

    var remoteNovels by mutableStateOf<List<Novel>>(emptyList())
        private set
    var remoteTotalCount by mutableStateOf(478)
        private set
    var hasMoreRemote by mutableStateOf(true)
        private set
    var isLoadingRemote by mutableStateOf(false)
        private set
    var remoteError by mutableStateOf(false)
        private set
    private var currentRemotePage = 0
    private var lastQueryKey = ""
    private var activeRequestId = 0

    suspend fun loadRemoteNovels(
        search: String,
        genre: String,
        status: String,
        reset: Boolean = false,
        forceReload: Boolean = false
    ) {
        val key = "$search|$genre|$status"
        if (reset) {
            if (!forceReload && key == lastQueryKey && remoteNovels.isNotEmpty()) {
                isLoadingRemote = false
                return
            }
            lastQueryKey = key
            currentRemotePage = 0
            remoteNovels = emptyList()
            hasMoreRemote = true
            remoteError = false
        } else {
            if (isLoadingRemote || !hasMoreRemote) return
        }

        val myRequestId = ++activeRequestId
        isLoadingRemote = true
        remoteError = false
        try {
            val nextPage = currentRemotePage + 1
            val searchTrimmed = search.trim()
            val nfQuery = if (searchTrimmed.isNotBlank()) {
                val aliases = SearchAliasHelper.getCuratedAliases(searchTrimmed)
                aliases.firstOrNull { !it.equals(searchTrimmed, ignoreCase = true) && it.length > 3 } ?: searchTrimmed
            } else ""

            val isSearch = searchTrimmed.isNotBlank()
            val reqTimeout = if (isSearch) 5000L else 10000L
            var zkResults = emptyList<Novel>()
            val (result, nfResults, syoResults) = coroutineScope {
                val snTask = async {
                    withTimeoutOrNull(reqTimeout) {
                        SakuraNovelApi.fetchNovels(
                            page = nextPage,
                            perPage = if (isSearch) 8 else 20,
                            search = search.ifBlank { null }
                        )
                    }
                }
                val nfTask = async {
                    withTimeoutOrNull(reqTimeout) {
                        if (isSearch && nextPage == 1) {
                            NovelFireApi.searchNovels(nfQuery)
                                .distinctBy { it.id }
                                .take(10)
                        } else if (!isSearch) {
                            NovelFireApi.fetchPopularNovels(nextPage)
                        } else emptyList()
                    }.orEmpty()
                }
                val syoTask = async {
                    withTimeoutOrNull(reqTimeout) {
                        if (isSearch && nextPage == 1) {
                            SyosetsuApi.searchNovels(nfQuery, limit = 8)
                        } else if (!isSearch) {
                            SyosetsuApi.fetchPopularNovels(page = nextPage, perPage = 20)
                        } else emptyList()
                    }.orEmpty()
                }
                val zkTask = if (nextPage == 1) async {
                    withTimeoutOrNull(if (isSearch) 1500L else 8000L) { ZeroKaitoApi.fetchAllCatalog() }.orEmpty()
                } else null
                val snRes = snTask.await()
                val nfRes = nfTask.await()
                val syoRes = syoTask.await()
                zkResults = zkTask?.await().orEmpty()
                Triple(snRes, nfRes, syoRes)
            }
            if (myRequestId != activeRequestId) return

            val mergedRemote = (zkResults + syoResults + result?.novels.orEmpty() + nfResults)
            if (result == null && nfResults.isEmpty() && syoResults.isEmpty() && zkResults.isEmpty()) {
                hasMoreRemote = false
                remoteError = true
                return
            }

            if (mergedRemote.isNotEmpty()) {
                val sortedIncoming = mergedRemote.sortedByDescending { it.chapters }
                val existingByNorm = remoteNovels.associateBy { SearchAliasHelper.normalize(it.title) }.toMutableMap()
                val existingLocalTitles = novels.map { SearchAliasHelper.normalize(it.title) }.toSet()

                val toAdd = mutableListOf<Novel>()
                for (n in sortedIncoming) {
                    val key = SearchAliasHelper.normalize(n.title)
                    val matchGenre = genre == "Semua" || n.genres.any { it.equals(genre, ignoreCase = true) }
                    val matchStatus = status == "Semua" || n.status.equals(status, ignoreCase = true)
                    if (!matchGenre || !matchStatus) continue

                    val prev = existingByNorm[key]
                    if (prev != null) {
                        if (n.chapters > prev.chapters) {
                            existingByNorm[key] = applySavedState(n)
                        }
                    } else if (key !in existingLocalTitles) {
                        val applied = applySavedState(n)
                        existingByNorm[key] = applied
                        toAdd.add(applied)
                    }
                }
                remoteNovels = existingByNorm.values.toList()
                currentRemotePage = nextPage
                hasMoreRemote = !isSearch && (result?.hasNextPage == true || nfResults.isNotEmpty() || syoResults.isNotEmpty())
                val totalCnt = result?.totalCount ?: 0
                if (totalCnt > 0) {
                    remoteTotalCount = totalCnt
                }
            } else {
                hasMoreRemote = false
                if (reset && search.isBlank()) {
                    remoteError = true
                }
            }
        } finally {
            if (myRequestId == activeRequestId) {
                isLoadingRemote = false
            }
        }
    }

    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inflightChapterJobs = ConcurrentHashMap<String, Deferred<Boolean>>()
    private val loadingChapterNovels = mutableStateMapOf<String, Boolean>()
    private val loadedChapterPages = mutableMapOf<String, Int>()
    private val hasMoreChaptersMap = mutableStateMapOf<String, Boolean>()

    fun isLoadingChaptersFor(novelId: String): Boolean = loadingChapterNovels[novelId] == true
    fun hasMoreChapters(novelId: String): Boolean = hasMoreChaptersMap[novelId] == true

    suspend fun loadSakuraChaptersIfNeeded(novelId: String, loadNextPage: Boolean = false): Boolean {
        val target = getNovelById(novelId) ?: return false
        if (novelId.startsWith("zk_")) {
            if (target.chaptersList.isNotEmpty()) return true
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val (chList, thumbCover) = withTimeoutOrNull(30000L) {
                        ZeroKaitoApi.fetchChapters(novelId) { partial, pThumb ->
                            repoScope.launch(Dispatchers.Main) {
                                val updater: (Novel) -> Novel = { n ->
                                    if (n.id == novelId && n.chaptersList.size < partial.size) {
                                        n.copy(
                                            coverUrl = n.coverUrl.ifBlank { pThumb.orEmpty() },
                                            chapters = maxOf(n.chapters, partial.size),
                                            chaptersList = partial
                                        )
                                    } else n
                                }
                                novels = novels.map(updater)
                                remoteNovels = remoteNovels.map(updater)
                            }
                        }
                    } ?: (emptyList<ChapterItem>() to null)
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            hasMoreChaptersMap[novelId] = false
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    n.copy(
                                        coverUrl = n.coverUrl.ifBlank { thumbCover.orEmpty() },
                                        chapters = chList.size,
                                        chaptersList = chList
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            reconcileOngoingShelfOnChapterUpdate(novelId, chList.size)
                            true
                        } else {
                            false
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if ((novelId.startsWith("cm_") && novelId != "cm_knightsmagic") ||
            novelId == "nf_konosuba-gods-blessing-on-this-wonderful-world-light-novel-vol-1-17" ||
            novelId == "nf_overlord-wn" ||
            novelId == "nf_86-eighty-six"
        ) {
            if (target.chaptersList.isNotEmpty()) return true
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val chList = withTimeoutOrNull(15000L) {
                        AkashicRecordsApi.fetchChaptersForNovel(novelId)
                    }.orEmpty()
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            hasMoreChaptersMap[novelId] = false
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) n.copy(chapters = chList.size, chaptersList = chList) else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            reconcileOngoingShelfOnChapterUpdate(novelId, chList.size)
                            true
                        } else false
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if (novelId.startsWith("syo_") || novelId == "cm_knightsmagic") {
            val ncode = if (novelId == "cm_knightsmagic") "n3556o" else novelId.removePrefix("syo_")
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            val currentPage = loadedChapterPages[novelId] ?: 0
            if (!loadNextPage && currentPage > 0) return true
            if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false

            val nextPage = currentPage + 1
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val (chList, hasMore) = withTimeoutOrNull(12000L) {
                        SyosetsuApi.fetchChapters(ncode, page = nextPage)
                    } ?: (emptyList<ChapterItem>() to false)
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            loadedChapterPages[novelId] = nextPage
                            hasMoreChaptersMap[novelId] = hasMore
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    val byNum = LinkedHashMap<Int, ChapterItem>()
                                    for (c in n.chaptersList) byNum[c.number] = c
                                    for (c in chList) byNum[c.number] = c
                                    for (num in 1..n.chapters) {
                                        if (!byNum.containsKey(num)) {
                                            byNum[num] = ChapterItem(
                                                num,
                                                "Chapter $num",
                                                "—",
                                                "8 min read",
                                                externalUrl = "https://ncode.syosetu.com/$ncode/$num/"
                                            )
                                        }
                                    }
                                    val merged = byNum.values.sortedBy { it.number }
                                    n.copy(chaptersList = merged)
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)

                            repoScope.launch {
                                val translated = SyosetsuApi.translateChapterTitlesInBackground(ncode, nextPage, chList)
                                if (!translated.isNullOrEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        val titleUpdater: (Novel) -> Novel = { n ->
                                            if (n.id == novelId) {
                                                val byNum = LinkedHashMap<Int, ChapterItem>()
                                                for (c in n.chaptersList) byNum[c.number] = c
                                                for (c in translated) byNum[c.number] = c
                                                n.copy(chaptersList = byNum.values.sortedBy { it.number })
                                            } else n
                                        }
                                        novels = novels.map(titleUpdater)
                                        remoteNovels = remoteNovels.map(titleUpdater)
                                    }
                                }
                            }
                            true
                        } else false
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if (novelId == "lp_umineko") {
            if (target.chaptersList.isNotEmpty()) return true
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val chList = withTimeoutOrNull(15000L) { UminekoApi.fetchChapters() }.orEmpty()
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            hasMoreChaptersMap[novelId] = false
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) n.copy(chapters = chList.size, chaptersList = chList) else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            reconcileOngoingShelfOnChapterUpdate(novelId, chList.size)
                            true
                        } else false
                    }
                } finally {
                    withContext(Dispatchers.Main) {
                        loadingChapterNovels[novelId] = false
                        inflightChapterJobs.remove(novelId)
                    }
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        if ((novelId.startsWith("nf_") && target.sakuraSeriId == null) || novelId == "reverend") {
            val slug = if (novelId == "reverend") "reverend-insanity" else novelId.removePrefix("nf_")
            inflightChapterJobs[novelId]?.let { activeJob ->
                if (activeJob.isActive) return activeJob.await()
            }
            val currentPage = loadedChapterPages[novelId] ?: 0
            if (!loadNextPage && currentPage > 0) return true
            if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false

            val nextPage = currentPage + 1
            loadingChapterNovels[novelId] = true
            val deferred = repoScope.async {
                try {
                    val needDetail = nextPage == 1 &&
                        (target.author == "Unknown" || target.synopsis.isBlank() || target.synopsis.startsWith("Light Novel lengkap") || target.chapters <= 100)
                    val (detail, chPair) = coroutineScope {
                        val dTask = async {
                            if (needDetail) withTimeoutOrNull(10000L) { NovelFireApi.fetchDetail(slug) } else null
                        }
                        val cTask = async {
                            withTimeoutOrNull(9000L) {
                                NovelFireApi.fetchChapters(slug, page = nextPage)
                            } ?: (emptyList<ChapterItem>() to false)
                        }
                        dTask.await() to cTask.await()
                    }
                    val (chList, hasMore) = chPair
                    withContext(Dispatchers.Main) {
                        if (chList.isNotEmpty()) {
                            loadedChapterPages[novelId] = nextPage
                            val updater: (Novel) -> Novel = { n ->
                                if (n.id == novelId) {
                                    val baseMerged = if (nextPage == 1) chList else {
                                        val seen = n.chaptersList.map { it.number }.toSet()
                                        n.chaptersList + chList.filter { it.number !in seen }
                                    }
                                    val totalCh = if (hasMore) {
                                        maxOf(detail?.chapters ?: n.chapters, baseMerged.size)
                                    } else {
                                        baseMerged.size
                                    }
                                    val fullList = if (hasMore && nextPage == 1 && totalCh > baseMerged.size) {
                                        // Guessed tail URLs are only
                                        // sound when the fetched list
                                        // itself proves the scheme:
                                        // every fetched chapter URL is
                                        // /book/<slug>/chapter-<its own
                                        // number>. A shifted scheme
                                        // (URL number != chapter number)
                                        // must be fetched, not guessed:
                                        // guessing served the wrong
                                        // chapter under a right title.
                                        val schemeVerified = baseMerged.isNotEmpty() &&
                                            baseMerged.all { ch ->
                                                ch.externalUrl ==
                                                    "https://novelfire.net/book/$slug/chapter-${ch.number}"
                                            }
                                        if (schemeVerified) {
                                            val existingNums = baseMerged.map { it.number }.toHashSet()
                                            val tail = ArrayList<ChapterItem>(totalCh - baseMerged.size)
                                            for (num in 1..totalCh) {
                                                if (num !in existingNums) {
                                                    tail.add(
                                                        ChapterItem(
                                                            number = num,
                                                            title = "Chapter $num",
                                                            reads = "",
                                                            readTime = "LN",
                                                            externalUrl = "https://novelfire.net/book/$slug/chapter-$num"
                                                        )
                                                    )
                                                }
                                            }
                                            (baseMerged + tail).sortedBy { it.number }
                                        } else baseMerged
                                    } else {
                                        baseMerged
                                    }
                                    n.copy(
                                        author = detail?.author ?: n.author,
                                        synopsis = detail?.synopsis ?: n.synopsis,
                                        genres = detail?.genres ?: n.genres,
                                        status = detail?.status ?: n.status,
                                        chapters = totalCh,
                                        chaptersList = fullList
                                    )
                                } else n
                            }
                            novels = novels.map(updater)
                            remoteNovels = remoteNovels.map(updater)
                            // Keep paging when the guessed tail was
                            // refused (unverified URL scheme): the
                            // remaining chapters must be fetched.
                            val after = getNovelById(novelId)
                            hasMoreChaptersMap[novelId] =
                                hasMore && after != null &&
                                    after.chaptersList.size < after.chapters
                            reconcileOngoingShelfOnChapterUpdate(novelId, getNovelById(novelId)?.chapters ?: 0)
                            true
                        } else {
                            if (loadNextPage) hasMoreChaptersMap[novelId] = false
                            false
                        }
                    }
                } finally {
                    withContext(Dispatchers.Main) { loadingChapterNovels[novelId] = false }
                    inflightChapterJobs.remove(novelId)
                }
            }
            inflightChapterJobs[novelId] = deferred
            return deferred.await()
        }
        val wpId = target.sakuraSeriId ?: novelId.removePrefix("sn_").toIntOrNull() ?: return false

        inflightChapterJobs[novelId]?.let { activeJob ->
            if (activeJob.isActive) {
                return activeJob.await()
            }
        }

        val currentPage = loadedChapterPages[novelId] ?: 0
        if (!loadNextPage && currentPage > 0) return true
        if (loadNextPage && hasMoreChaptersMap[novelId] == false) return false

        val nextPage = currentPage + 1
        loadingChapterNovels[novelId] = true

        val deferred = repoScope.async {
            try {
                val perPage = 100
                val result = withTimeoutOrNull(15000L) {
                    SakuraNovelApi.fetchChaptersForSeri(wpId, page = nextPage, perPage = perPage)
                }
                withContext(Dispatchers.Main) {
                    if (result != null && result.chapters.isNotEmpty()) {
                        loadedChapterPages[novelId] = nextPage
                        hasMoreChaptersMap[novelId] = false
                        val totalCh = maxOf(result.totalCount, target.chapters, result.chapters.size)
                        val updater: (Novel) -> Novel = { n ->
                            if (n.id == novelId) {
                                val byNum = LinkedHashMap<Int, ChapterItem>()
                                for (c in n.chaptersList) byNum[c.number] = c
                                for (c in result.chapters) byNum[c.number] = c
                                for (num in 1..totalCh) {
                                    if (!byNum.containsKey(num)) {
                                        byNum[num] = ChapterItem(
                                            number = num,
                                            title = "Chapter $num",
                                            reads = "",
                                            readTime = "8 min read"
                                        )
                                    }
                                }
                                n.copy(
                                    chaptersList = byNum.values.sortedBy { it.number },
                                    chapters = totalCh
                                )
                            } else n
                        }
                        novels = novels.map(updater)
                        remoteNovels = remoteNovels.map(updater)
                        reconcileOngoingShelfOnChapterUpdate(novelId, totalCh)

                        if (nextPage == 1 && result.hasNextPage && totalCh > perPage) {
                            val totalPages = ((totalCh + perPage - 1) / perPage).coerceAtMost(20)
                            repoScope.launch {
                                val extraChapters: List<ChapterItem> = coroutineScope {
                                    (2..totalPages).map { p ->
                                        async {
                                            withTimeoutOrNull(15000L) {
                                                SakuraNovelApi.fetchChaptersForSeri(wpId, page = p, perPage = perPage).chapters
                                            }.orEmpty()
                                        }
                                    }.map { it.await() }.flatten()
                                }
                                if (extraChapters.isNotEmpty()) {
                                    withContext(Dispatchers.Main) {
                                        val bgUpdater: (Novel) -> Novel = { n ->
                                            if (n.id == novelId) {
                                                val byNum = LinkedHashMap<Int, ChapterItem>()
                                                for (c in n.chaptersList) byNum[c.number] = c
                                                for (c in extraChapters) byNum[c.number] = c
                                                n.copy(chaptersList = byNum.values.sortedBy { it.number })
                                            } else n
                                        }
                                        novels = novels.map(bgUpdater)
                                        remoteNovels = remoteNovels.map(bgUpdater)
                                    }
                                }
                            }
                        }
                        true
                    } else {
                        if (loadNextPage) hasMoreChaptersMap[novelId] = false
                        false
                    }
                }
            } finally {
                withContext(Dispatchers.Main) {
                    loadingChapterNovels[novelId] = false
                }
                inflightChapterJobs.remove(novelId)
            }
        }
        inflightChapterJobs[novelId] = deferred
        return deferred.await()
    }

    suspend fun loadChapterContent(
        novelId: String,
        chapter: ChapterItem,
        onPartial: ((String) -> Unit)? = null
    ): String? {
        DownloadManager.getDownloadedNovelChapterText(novelId, chapter.number)?.let { return it }
        chapter.content?.takeIf { it.isNotBlank() }?.let { return it }
        if (!chapter.externalUrl.isNullOrBlank()) {
            val extUrl = chapter.externalUrl
            // Route by exact host, never by substring: "evil.com/?x=novelfire.net"
            // must not be dispatched as a NovelFire chapter.
            if (isAllowedHost(extUrl, ZeroKaitoApi.ALLOWED_HOSTS)) {
                val idBody = withTimeoutOrNull(18000L) {
                    ZeroKaitoApi.fetchChapterContent(extUrl)
                }
                if (!idBody.isNullOrBlank()) return idBody
            }
            if (extUrl.startsWith("scribd://")) {
                val body = withTimeoutOrNull(20000L) {
                    ScribdApi.fetchChapterContent(extUrl)
                }
                if (!body.isNullOrBlank()) {
                    if (extUrl.startsWith("scribd://888585392/") && appSettings.autoTranslateId) {
                        return AutoTranslator.translateEnToId(
                            body,
                            cacheKey = "tr_scribd_v2_${novelId}_ch_${chapter.number}"
                        )
                    }
                    return body
                }
            }
            if (isAllowedHost(extUrl, AkashicRecordsApi.DARKTRANSLATION_HOSTS)) {
                val idBody = withTimeoutOrNull(18000L) {
                    AkashicRecordsApi.fetchDarkTranslationChapterContent(extUrl)
                }
                if (!idBody.isNullOrBlank()) return idBody
            }
            val rawEn = withTimeoutOrNull(18000L) {
                when {
                    isAllowedHost(extUrl, UminekoApi.ALLOWED_HOSTS) -> UminekoApi.fetchChapterContent(extUrl)
                    isAllowedHost(extUrl, AkashicRecordsApi.WP_DISPATCH_HOSTS) ->
                        AkashicRecordsApi.fetchChapterContent(extUrl)
                    isAllowedHost(extUrl, SyosetsuApi.ALLOWED_HOSTS) -> SyosetsuApi.fetchChapterContent(extUrl)
                    extUrl.startsWith("wtrlab://") || extUrl.startsWith("fliphtml5://") ||
                        isAllowedHost(extUrl, NovelFireApi.ALLOWED_HOSTS) ->
                        NovelFireApi.fetchChapterContent(extUrl)
                    // Any other host is NOT fetched: chapter content may only
                    // come from the allowlisted novel sources above. The old
                    // else-branch fetched arbitrary URLs as generic pages
                    // (SSRF). Unknown hosts fall through to the Sakura /
                    // local fallbacks below.
                    else -> null
                }
            }
            if (!rawEn.isNullOrBlank()) {
                if (!appSettings.autoTranslateId) return rawEn
                return AutoTranslator.translateEnToId(
                    rawEn,
                    cacheKey = "${novelId}_ch${chapter.number}",
                    onPartial = onPartial
                )
            }
        }
        // Sakura fallthrough is only for Sakura-sourced novels. A
        // failed Syosetsu/WP/NovelFire chapter must not be answered
        // with a Sakura post (or a local sample) of another work
        // just because a postId / numeric id happened to be present.
        val novel = getNovelById(novelId)
        val isSakuraNovel = novel?.sakuraSeriId != null || novelId.startsWith("sn_")
        if (chapter.postId != null && isSakuraNovel) {
            val fetched = withTimeoutOrNull(15000L) {
                SakuraNovelApi.fetchChapterContent(chapter.postId)
            }
            if (!fetched.isNullOrBlank()) return fetched
        }
        val wpIdFallback = novel?.sakuraSeriId
            ?: novelId.removePrefix("sn_").toIntOrNull().takeIf { novelId.startsWith("sn_") }
        if (wpIdFallback != null && chapter.postId == null) {
            val page = ((chapter.number - 1).coerceAtLeast(0) / 100) + 1
            val pageRes = withTimeoutOrNull(12000L) {
                SakuraNovelApi.fetchChaptersForSeri(wpIdFallback, page = page, perPage = 100)
            }
            // Match by chapter number exactly. The old positional fallback
            // ((number - 1) % 100) could return a DIFFERENT chapter's postId
            // and silently show the wrong chapter's content.
            val matchedPostId = pageRes?.chapters
                ?.firstOrNull { it.number == chapter.number }?.postId
            if (matchedPostId != null) {
                val fetched = withTimeoutOrNull(15000L) {
                    SakuraNovelApi.fetchChapterContent(matchedPostId)
                }
                if (!fetched.isNullOrBlank()) return fetched
            }
        }
        // Local samples exist only for their exact bundled novel ids.
        return if (chapter.externalUrl.isNullOrBlank() && chapter.postId == null) {
            LocalNovelChapters.getChapterContent(novelId, chapter.number)
        } else null
    }

    var isLoggedIn by mutableStateOf(false)
    var avatarColor by mutableStateOf(0xFF1F1E2E)
    var avatarText by mutableStateOf("G")
    var avatarImagePath by mutableStateOf("")
    var bannerImagePath by mutableStateOf("")
    var bannerColor by mutableStateOf(0xFF2B2D31L)
    var profileMusic by mutableStateOf<ProfileMusicTrack?>(null)
    var savedMusicTracks by mutableStateOf<List<ProfileMusicTrack>>(emptyList())

    var userProfile by mutableStateOf(
        UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "No bio yet",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList()
        )
    )

    var notificationSettings by mutableStateOf(NotificationSettings())
    var privacySettings by mutableStateOf(PrivacySettings())
    var appSettings by mutableStateOf(AppSettings())

    fun updateAppSettings(newSettings: AppSettings) {
        appSettings = newSettings
        GuestStorage.saveAppSettings(newSettings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }

    fun applyCloudSettings(
        app: AppSettings,
        notif: NotificationSettings,
        priv: PrivacySettings
    ) {
        appSettings = app
        notificationSettings = notif
        privacySettings = priv
        GuestStorage.saveAppSettings(app)
        GuestStorage.saveNotificationSettings(notif)
        GuestStorage.savePrivacySettings(priv)
    }

    fun loadCustomFontFamily(): androidx.compose.ui.text.font.FontFamily? {
        val path = appSettings.customFontPath
        if (path.isBlank()) return null
        val lower = path.lowercase()
        if (!lower.endsWith(".ttf") && !lower.endsWith(".otf")) return null
        return try {
            val file = java.io.File(path)
            if (file.exists() && LiterateCache.isSafeLocalMediaFile(file)) {
                androidx.compose.ui.text.font.FontFamily(android.graphics.Typeface.createFromFile(file))
            } else null
        } catch (_: Exception) {
            null
        }
    }

    var myReview by mutableStateOf<ReviewItem?>(null)
    var myReviewsList by mutableStateOf<List<Pair<String, ReviewItem>>>(emptyList())

    val collectionCount: Int
        get() = novels.count { it.bookshelf != null }
    val readingCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.CURRENTLY_READING }
    val savedCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.WANT_TO_READ }
    val finishedCount: Int
        get() = novels.count { it.bookshelf == BookshelfType.READ }
    val ratedCount: Int
        get() = myReviewsList.size

    private fun persistProfile() {
        GuestStorage.saveProfile(userProfile, isLoggedIn, avatarText, avatarColor)
        SupabaseSync.pushProfile(userProfile)
    }

    fun applyCloudProfile(
        name: String,
        username: String,
        email: String,
        bio: String,
        favoriteGenres: List<String>,
        uid: Long = userProfile.uid,
        cloudAvatarColor: Long = 0L,
        cloudBannerColor: Long = 0L
    ) {
        val cleanDisplayEmail = email.replace("+literate@", "@", ignoreCase = true)
        userProfile = userProfile.copy(
            name = name.ifBlank { userProfile.name },
            username = username.ifBlank { userProfile.username },
            email = cleanDisplayEmail.ifBlank { userProfile.email },
            bio = bio.ifBlank { userProfile.bio },
            favoriteGenres = if (favoriteGenres.isNotEmpty()) {
                favoriteGenres.map { normalizeGenreLabel(it) }.filter { it.isNotBlank() }.distinct()
            } else userProfile.favoriteGenres,
            uid = if (uid >= 80000001L) uid else userProfile.uid
        )
        if (cloudAvatarColor > 0L) avatarColor = cloudAvatarColor
        if (cloudBannerColor > 0L) {
            bannerColor = cloudBannerColor
            GuestStorage.saveProfileBannerColor(cloudBannerColor)
        }
        if (userProfile.name.isNotBlank() && userProfile.name != "Tamu (Guest)") {
            avatarText = userProfile.name.take(1).uppercase()
        }
        GuestStorage.saveProfile(userProfile, isLoggedIn, avatarText, avatarColor)
    }

    fun applyCloudCollections(
        items: List<Triple<String, String, String>>,
        shelves: Map<String, BookshelfType>
    ) {
        savedBookshelves.clear()
        savedBookshelves.putAll(shelves)
        GuestStorage.saveBookshelves(savedBookshelves)

        val existingIds = novels.map { it.id }.toSet()
        val extraNovels = items.mapNotNull { (id, title, coverUrl) ->
            val shelf = shelves[id]
            if (id in existingIds || shelf == null) null
            else Novel(
                id = id,
                title = title.ifBlank { id },
                coverUrl = coverUrl,
                rating = 0.0,
                totalVotes = 0,
                status = "Ongoing",
                chapters = 1,
                genres = emptyList(),
                author = "",
                originalLanguage = "",
                releaseYear = 0,
                synopsis = "",
                bookshelf = shelf
            )
        }
        novels = (novels + extraNovels).map { n ->
            n.copy(bookshelf = shelves[n.id])
        }
        remoteNovels = remoteNovels.map { n ->
            n.copy(bookshelf = shelves[n.id])
        }
        refreshFavoriteGenres()
    }

    fun applyCloudReadingProgress(progressMap: Map<String, ReadingProgress>) {
        // Per-item merge, never wholesale replace (21 Dec 2026
        // review): newer local progress and local-only rows survive
        // a pull; a cloud row wins only on stamp with no local
        // write/delete still in flight for that item.
        val pendingPushIds = SupabaseSync.pendingProgressPushIds("novel")
        val pendingDeleteIds = SupabaseSync.pendingProgressDeleteIds("novel")
        val mergedProgress = mergeNovelProgress(
            savedProgress, progressMap, pendingPushIds, pendingDeleteIds
        )
        // Local entry beat a cloud row on stamp but its push is not
        // in flight (failed, or predates login): re-push so cloud
        // converges instead of re-litigating every pull.
        for ((id, cloudProg) in progressMap) {
            val local = savedProgress[id] ?: continue
            if (id in pendingPushIds || id in pendingDeleteIds ||
                local.updatedAtMs <= cloudProg.updatedAtMs
            ) continue
            SupabaseSync.pushReadingProgress(
                "novel", id, local.currentChapter, local.totalChapters,
                clientUpdatedAtMs = local.updatedAtMs,
                isConvergenceRepush = true
            )
        }
        savedProgress.clear()
        savedProgress.putAll(mergedProgress)
        GuestStorage.saveReadingProgress(savedProgress)

        val existingIds = novels.map { it.id }.toSet()
        val missingFromLocal = mergedProgress.entries.mapNotNull { (id, prog) ->
            if (id in existingIds) return@mapNotNull null
            val fromRemote = remoteNovels.find { it.id == id }
            if (fromRemote != null) {
                fromRemote.copy(readingProgress = prog, bookshelf = savedBookshelves[id] ?: fromRemote.bookshelf)
            } else {
                val cleanTitle = id
                    .removePrefix("sn_").removePrefix("zk_").removePrefix("nf_").removePrefix("sy_")
                    .replace('-', ' ').replace('_', ' ').trim()
                    .split(Regex("\\s+"))
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { w -> w.replaceFirstChar { c -> c.uppercase() } }
                    .ifBlank { id }
                Novel(
                    id = id,
                    title = cleanTitle,
                    coverUrl = "",
                    rating = 0.0,
                    totalVotes = 0,
                    status = "Ongoing",
                    chapters = prog.totalChapters.coerceAtLeast(1),
                    genres = emptyList(),
                    author = "",
                    originalLanguage = "",
                    releaseYear = 0,
                    synopsis = "",
                    bookshelf = savedBookshelves[id],
                    readingProgress = prog
                )
            }
        }

        novels = (novels + missingFromLocal).map { n ->
            n.copy(readingProgress = mergedProgress[n.id])
        }
        remoteNovels = remoteNovels.map { n ->
            n.copy(readingProgress = mergedProgress[n.id])
        }
        refreshFavoriteGenres()
    }

    fun signIn(identifier: String) {
        isLoggedIn = true
        val trimmed = identifier.trim()
        if (trimmed.isNotBlank()) {
            val isEmail = trimmed.contains("@") && !trimmed.startsWith("@")
            val derivedName = (if (isEmail) trimmed.substringBefore("@") else trimmed.removePrefix("@"))
                .ifBlank { userProfile.name }
            userProfile = userProfile.copy(
                name = if (userProfile.name == "Tamu (Guest)") derivedName else userProfile.name,
                username = if (userProfile.username == "@guest") "@$derivedName" else userProfile.username,
                email = if (isEmail) trimmed else userProfile.email,
                uid = if (userProfile.uid < 80000001L) GuestStorage.allocateNextLocalUid() else userProfile.uid
            )
            if (avatarText == "G") {
                avatarText = userProfile.name.take(1).uppercase()
            }
        }
        persistProfile()
    }

    fun signUp(username: String, email: String, fullName: String = username) {
        isLoggedIn = true
        val cleanName = fullName.trim().removePrefix("@").ifBlank { userProfile.name }
        val cleanUser = username.trim().let { if (it.startsWith("@")) it else "@$it" }.lowercase()
        val allocatedUid = GuestStorage.allocateNextLocalUid()
        userProfile = userProfile.copy(
            name = cleanName,
            username = if (cleanUser.length > 1) cleanUser else userProfile.username,
            email = email.trim().ifBlank { userProfile.email },
            uid = allocatedUid
        )
        avatarText = cleanName.take(1).uppercase().ifBlank { "G" }
        GuestStorage.registerLocalAccount(userProfile.username, userProfile.email)
        persistProfile()
    }

    fun signOut() {
        SupabaseSync.signOut()
        isLoggedIn = false
        GuestStorage.clearAccountLocalData()
        ComicRepository.clearLocalCollections()
        savedBookshelves.clear()
        savedProgress.clear()
        novels = novels.map { it.copy(bookshelf = null, readingProgress = null) }
        remoteNovels = remoteNovels.map { it.copy(bookshelf = null, readingProgress = null) }
        userProfile = UserProfile(
            name = "Tamu (Guest)",
            username = "@guest",
            email = "",
            bio = "No bio yet",
            totalCollections = 0,
            totalReading = 0,
            totalFinished = 0,
            favoriteGenres = emptyList(),
            uid = 80000001L,
            usernameUpdatedAtMs = 0L
        )
        avatarText = "G"
        avatarColor = 0xFF1F1E2E
        bannerColor = 0xFF111827
        avatarImagePath = ""
        bannerImagePath = ""
        profileMusic = null
        savedMusicTracks = emptyList()
        appSettings = AppSettings()
        notificationSettings = NotificationSettings()
        privacySettings = PrivacySettings()
        GuestStorage.saveProfile(userProfile, false, avatarText, avatarColor)
    }

    fun updateAvatar(label: String, colorHex: Long) {
        avatarText = label
        avatarColor = colorHex
        persistProfile()
        SupabaseSync.pushProfile(userProfile)
    }

    fun normalizeGenreLabel(raw: String): String {
        val trimmed = raw.trim()
        return when (trimmed.lowercase()) {
            "bahasa indonesia", "indonesia", "english", "japanese", "korean", "chinese", "all", "semua" -> ""
            "aksi" -> "Action"
            "petualangan" -> "Adventure"
            "komedi" -> "Comedy"
            "fantasi" -> "Fantasy"
            "romantis", "romansa" -> "Romance"
            "supranatural" -> "Supernatural"
            "horor" -> "Horror"
            "misteri" -> "Mystery"
            "sejarah" -> "Historical"
            "olahraga" -> "Sports"
            "psikologis" -> "Psychological"
            "tragedi" -> "Tragedy"
            "kehidupan sekolah", "sekolah" -> "School Life"
            "seni bela diri", "bela diri" -> "Martial Arts"
            "fiksi ilmiah" -> "Sci-Fi"
            "penggalan kehidupan" -> "Slice of Life"
            "reinkarnasi" -> "Reincarnation"
            "sistem" -> "System"
            "dewasa" -> "Mature"
            "gelap" -> "Dark"
            else -> trimmed
        }
    }

    fun computeAccurateFavoriteGenres(): List<String> {
        val scores = mutableMapOf<String, Int>()
        fun addGenre(rawGenre: String, weight: Int) {
            val g = normalizeGenreLabel(rawGenre)
            if (g.isNotBlank()) {
                scores[g] = (scores[g] ?: 0) + weight
            }
        }

        (novels + remoteNovels)
            .distinctBy { it.id }
            .filter { it.bookshelf != null || it.readingProgress != null }
            .forEach { n ->
                val shelfWeight = if (n.bookshelf != null) 2 else 0
                val progressWeight = n.readingProgress?.let { 2 + (it.currentChapter / 5).coerceAtMost(6) } ?: 0
                val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
                n.genres.forEach { addGenre(it, totalWeight) }
            }

        val comicProgressById = GuestStorage.loadAllComicProgress().associateBy { it.comicId }
        val bookmarkedComics = BookshelfType.entries
            .flatMap { ComicRepository.getBookmarkedComics(it) }
            .distinctBy { it.id }
        val comicIds = (bookmarkedComics.map { it.id } + comicProgressById.keys).distinct()
        comicIds.forEach { cid ->
            val comic = ComicRepository.getComicById(cid) ?: return@forEach
            val shelfWeight = if (ComicRepository.getComicBookshelf(cid) != null) 2 else 0
            val progressWeight = comicProgressById[cid]?.let { 2 + (it.effectivePosition / 5).coerceAtMost(6) } ?: 0
            val totalWeight = (shelfWeight + progressWeight).coerceAtLeast(1)
            comic.genres.forEach { addGenre(it, totalWeight) }
        }

        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(5)
            .map { it.key }
    }

    private fun refreshFavoriteGenres() {
        repoScope.launch(Dispatchers.Default) {
            val computed = computeAccurateFavoriteGenres()
            withContext(Dispatchers.Main) {
                if (computed != userProfile.favoriteGenres) {
                    userProfile = userProfile.copy(favoriteGenres = computed)
                    persistProfile()
                }
            }
        }
    }

    fun updateReadingProgress(novelId: String, chapterNumber: Int, isChapterFinished: Boolean = false) {
        val target = getNovelById(novelId) ?: return
        val clamped = chapterNumber.coerceIn(1, target.chapters.coerceAtLeast(1))
        val newProgress = ReadingProgress(
            currentChapter = clamped,
            totalChapters = target.chapters,
            lastReadText = "Terakhir dibaca baru saja",
            updatedAtMs = System.currentTimeMillis()
        )
        val isCompleted = target.status.equals("Completed", ignoreCase = true) ||
            target.status.equals("Tamat", ignoreCase = true)
        val isLastChapter = clamped >= target.chapters && !hasMoreChapters(novelId)
        val newShelf: BookshelfType? = when {
            isLastChapter && isChapterFinished && (target.bookshelf != null || isCompleted) -> BookshelfType.READ
            target.bookshelf == BookshelfType.READ && isLastChapter -> BookshelfType.READ
            target.bookshelf != null -> BookshelfType.CURRENTLY_READING
            else -> null
        }

        savedProgress[novelId] = newProgress
        if (newShelf != null) {
            savedBookshelves[novelId] = newShelf
            GuestStorage.saveBookshelves(savedBookshelves)
        }
        GuestStorage.saveReadingProgress(savedProgress)

        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) n.copy(readingProgress = newProgress, bookshelf = newShelf) else n
        }
        if (novels.any { it.id == novelId }) {
            novels = novels.map(updater)
        } else {
            val updated = updater(target)
            novels = novels + updated
            remoteNovels = remoteNovels.map(updater)
        }
        SupabaseSync.pushReadingProgress(
            "novel", novelId, clamped, target.chapters,
            clientUpdatedAtMs = newProgress.updatedAtMs
        )
        if (newShelf != null && target.bookshelf != newShelf) {
            SupabaseSync.pushCollectionItem("novel", novelId, target.title, target.coverUrl, newShelf)
        }
        refreshFavoriteGenres()
    }

    fun reconcileOngoingShelfOnChapterUpdate(novelId: String, newTotalChapters: Int) {
        if (newTotalChapters <= 0) return
        val target = getNovelById(novelId) ?: return
        val isOngoing = !target.status.equals("Tamat", ignoreCase = true) &&
            !target.status.equals("Completed", ignoreCase = true) &&
            !target.status.equals("Finished", ignoreCase = true)
        if (!isOngoing || target.bookshelf != BookshelfType.READ) return

        val prevProg = savedProgress[novelId]
        val prevTotal = prevProg?.totalChapters ?: target.chapters
        val curCh = prevProg?.currentChapter ?: 0
        if (newTotalChapters > prevTotal || curCh < newTotalChapters) {
            val updatedProg = (prevProg ?: ReadingProgress(curCh.coerceAtLeast(1), newTotalChapters, "Chapter baru tersedia"))
                .copy(
                    totalChapters = newTotalChapters,
                    updatedAtMs = System.currentTimeMillis()
                )
            savedProgress[novelId] = updatedProg
            savedBookshelves[novelId] = BookshelfType.CURRENTLY_READING
            GuestStorage.saveReadingProgress(savedProgress)
            GuestStorage.saveBookshelves(savedBookshelves)

            val updater: (Novel) -> Novel = { n ->
                if (n.id == novelId) n.copy(bookshelf = BookshelfType.CURRENTLY_READING, readingProgress = updatedProg) else n
            }
            novels = novels.map(updater)
            remoteNovels = remoteNovels.map(updater)
            SupabaseSync.pushCollectionItem("novel", novelId, target.title, target.coverUrl, BookshelfType.CURRENTLY_READING)
            SupabaseSync.pushReadingProgress(
                "novel", novelId, updatedProg.currentChapter, newTotalChapters,
                clientUpdatedAtMs = updatedProg.updatedAtMs
            )
            refreshFavoriteGenres()
        }
    }

    fun toggleReviewHelpful(novelId: String, reviewId: String) {
        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) {
                n.copy(
                    reviews = n.reviews.map { r ->
                        if (r.id == reviewId) r.copy(helpfulCount = r.helpfulCount + 1) else r
                    }
                )
            } else n
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
    }

    fun getNovelById(id: String): Novel? =
        novels.find { it.id == id } ?: remoteNovels.find { it.id == id }

    fun removeNovelProgress(novelId: String) {
        savedProgress.remove(novelId)
        GuestStorage.saveReadingProgress(savedProgress)
        val updater: (Novel) -> Novel = { n ->
            if (n.id == novelId) n.copy(readingProgress = null) else n
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
        SupabaseSync.deleteReadingProgress("novel", novelId)
    }

    fun updateBookshelf(novelId: String, shelf: BookshelfType?) {
        if (shelf != null) {
            savedBookshelves[novelId] = shelf
        } else {
            savedBookshelves.remove(novelId)
            savedProgress.remove(novelId)
            GuestStorage.saveReadingProgress(savedProgress)
            SupabaseSync.deleteReadingProgress("novel", novelId)
        }
        GuestStorage.saveBookshelves(savedBookshelves)

        val inLocal = novels.any { it.id == novelId }
        if (inLocal) {
            novels = novels.map {
                if (it.id == novelId) {
                    it.copy(
                        bookshelf = shelf,
                        readingProgress = if (shelf == null) null else it.readingProgress
                    )
                } else it
            }
        } else {
            val remote = remoteNovels.find { it.id == novelId }
            if (remote != null) {
                val updated = remote.copy(
                    bookshelf = shelf,
                    readingProgress = if (shelf == null) null else remote.readingProgress
                )
                novels = novels + updated
                remoteNovels = remoteNovels.map { if (it.id == novelId) updated else it }
            }
        }
        getNovelById(novelId)?.let { n ->
            SupabaseSync.pushCollectionItem("novel", novelId, n.title, n.coverUrl, shelf)
        }
        refreshFavoriteGenres()
    }

    fun addReview(novelId: String, stars: Float, content: String, isSpoiler: Boolean, progressTag: String?) {
        val newRev = ReviewItem(
            id = "rev_${System.currentTimeMillis()}",
            userName = userProfile.name,
            avatarColor = avatarColor,
            stars = stars,
            content = content,
            isSpoiler = isSpoiler,
            progressTag = progressTag
        )
        val novelTitle = getNovelById(novelId)?.title ?: "Novel"

        val listForNovel = savedReviewsByNovel.getOrPut(novelId) { mutableListOf() }
        listForNovel.add(0, newRev)

        val allSaved = mutableListOf<SavedUserReview>()
        for ((nid, revs) in savedReviewsByNovel) {
            val t = getNovelById(nid)?.title ?: if (nid == novelId) novelTitle else "Novel"
            for (r in revs) {
                allSaved.add(SavedUserReview(nid, t, r))
            }
        }
        GuestStorage.saveUserReviews(allSaved)

        val updater: (Novel) -> Novel = {
            if (it.id == novelId) {
                val updatedReviews = listOf(newRev) + it.reviews
                val newVotes = updatedReviews.size
                val newAvg = updatedReviews.map { r -> r.stars.toDouble() }.average()
                it.copy(
                    reviews = updatedReviews,
                    totalVotes = newVotes,
                    rating = (kotlin.math.round(newAvg * 10.0) / 10.0)
                )
            } else it
        }
        novels = novels.map(updater)
        remoteNovels = remoteNovels.map(updater)
        myReviewsList = listOf(novelTitle to newRev) + myReviewsList.filterNot { it.first == novelTitle }
        myReview = newRev
    }

    fun addComment(novelId: String, content: String) {
        val clean = content.trim()
        if (clean.isBlank()) return
        val newComment = CommentItem(
            id = "cmt_${System.currentTimeMillis()}",
            userName = userProfile.name,
            avatarColor = avatarColor,
            content = clean,
            timestampText = "Baru saja"
        )
        val updated = listOf(newComment) + commentsByNovel[novelId].orEmpty()
        commentsByNovel[novelId] = updated
        GuestStorage.saveComments(commentsByNovel.toMap())
    }

    private const val USERNAME_COOLDOWN_MS = 7L * 24L * 60L * 60L * 1000L

    fun getRemainingUsernameCooldownDays(): Int {
        val last = userProfile.usernameUpdatedAtMs
        if (last <= 0L) return 0
        val elapsed = System.currentTimeMillis() - last
        if (elapsed >= USERNAME_COOLDOWN_MS) return 0
        val remainingMs = USERNAME_COOLDOWN_MS - elapsed
        return ((remainingMs + 86_399_999L) / 86_400_000L).toInt().coerceIn(1, 7)
    }

    fun updateUserProfile(name: String, username: String, email: String, bio: String) {
        val oldUsername = userProfile.username
        val usernameChanged = !oldUsername.equals(username, ignoreCase = true)
        if (usernameChanged) {
            GuestStorage.replaceLocalUsername(oldUsername, username, email)
        }
        userProfile = userProfile.copy(
            name = name,
            username = username,
            email = email,
            bio = bio,
            usernameUpdatedAtMs = if (usernameChanged) System.currentTimeMillis() else userProfile.usernameUpdatedAtMs
        )
        persistProfile()
    }

    fun updateProfileAvatarImage(path: String) {
        avatarImagePath = path
        GuestStorage.saveProfileMedia(avatarImagePath, bannerImagePath)
        SupabaseSync.pushProfileMedia(isAvatar = true, localPath = path)
    }

    fun updateProfileBannerImage(path: String) {
        bannerImagePath = path
        GuestStorage.saveProfileMedia(avatarImagePath, bannerImagePath)
        SupabaseSync.pushProfileMedia(isAvatar = false, localPath = path)
    }

    fun updateProfileBannerColor(colorHex: Long) {
        bannerColor = colorHex
        bannerImagePath = ""
        GuestStorage.saveProfileBannerColor(colorHex)
        GuestStorage.saveProfileMedia(avatarImagePath, "")
        SupabaseSync.pushProfileMedia(isAvatar = false, localPath = "")
        SupabaseSync.pushProfile(userProfile)
    }

    fun setProfileMusicTrack(track: ProfileMusicTrack?) {
        profileMusic = track
        GuestStorage.saveProfileMusic(track)
        SupabaseSync.pushProfile(userProfile)
    }

    fun applyCloudProfileMedia(avatarPath: String, bannerPath: String) {
        avatarImagePath = avatarPath
        bannerImagePath = bannerPath
        GuestStorage.saveProfileMedia(avatarPath, bannerPath)
    }

    fun applyCloudProfileMusic(track: ProfileMusicTrack?) {
        profileMusic = track
        GuestStorage.saveProfileMusic(track)
    }

    fun toggleSavedMusicTrack(track: ProfileMusicTrack): Boolean {
        val exists = savedMusicTracks.any { it.videoId == track.videoId }
        val updated = if (exists) {
            savedMusicTracks.filterNot { it.videoId == track.videoId }
        } else {
            listOf(track) + savedMusicTracks
        }
        savedMusicTracks = updated
        GuestStorage.saveSavedMusicTracks(updated)
        return !exists
    }

    fun updateNotificationSettings(settings: NotificationSettings) {
        notificationSettings = settings
        GuestStorage.saveNotificationSettings(settings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }

    fun updatePrivacySettings(settings: PrivacySettings) {
        privacySettings = settings
        GuestStorage.savePrivacySettings(settings)
        SupabaseSync.pushSettings(appSettings, notificationSettings, privacySettings)
    }
}
