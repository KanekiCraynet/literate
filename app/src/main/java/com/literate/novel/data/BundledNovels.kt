package com.literate.novel.data

/**
 * Bundled starter catalog. After the 22 Dec 2026 provider swap only
 * entries with a live source remain: Syosetsu (kept) and Scribd.
 * Entries tied to NovelFire, SakuraNovel, AkashicRecords, Umineko,
 * ZeroKaito, and DarkTranslation were removed with their providers;
 * the six replacement providers fill the catalog remotely.
 */
internal val bundledInitialNovels: List<Novel> = listOf(
    Novel(
        id = "syo_n9669bk",
        title = "Mushoku Tensei (WN)",
        coverUrl = "",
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
        weeklyRank = null,
        // Syosetsu API: isr15=1, iszankoku=1 (verified
        // 30 Dec 2026). R15 stays gated, so the bundled row
        // must carry the flag the remote row carries;
        // without it guests saw a title whose chapter list
        // and content the gate silently refused.
        isAdult = true
    ),
    Novel(
        id = "syo_n2267be",
        title = "Re:Zero Kara Hajimeru Isekai Seikatsu (WN)",
        coverUrl = "",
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
        weeklyRank = null,
        isAdult = true // isr15=1, iszankoku=1, as above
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
