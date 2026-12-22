package id.nearyou.app.user

import id.nearyou.app.auth.signup.WordPairResource
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.longs.shouldBeLessThan
import kotlin.time.measureTime

/** `profile-edit` § "Reserved display names are rejected" — the policy table (#622). Add a row with every list change. */
class ReservedDisplayNamesTest : StringSpec({

    val reserved =
        listOf(
            // Brand: anywhere, glued, spaced, look-alikes.
            "NearYou",
            "NearYouID",
            "nearyou.id",
            "Near You ID",
            "Near You Indonesia",
            "Near YouID",
            "NearYou Official",
            "N3arYou Offic1al",
            "TeamNearYou",
            "teamnearyouindonesia",
            "n e a r y o u",
            "N.E.A.R.Y.O.U",
            "\uFF2E\uFF45\uFF41\uFF52\uFF39\uFF4F\uFF55",
            "N\u0435\u0430rY\u043Eu",
            // Staff words: whole word, anywhere in the name.
            "Admin",
            "ADMIN",
            "Admin NearYou",
            "Admin Toko",
            "Budi (Admin)",
            "a d m i n",
            "a.d.m.i.n",
            "Adm1n",
            "@admin",
            "@dmin!",
            "Addmin",
            "Admin123",
            "admin_01",
            "2admin",
            "\u00C1dmin",
            "A\u0336d\u0336m\u0336i\u0336n\u0336",
            "\u1D00\u1D05\u1D0D\u026A\u0274",
            "Ad\u200Dmin",
            "\u0251dmin",
            // Enclosed letters, and a decoration in a script without Latin, Greek or Cyrillic letters.
            "\uD83C\uDD50\uD83C\uDD53\uD83C\uDD5C\uD83C\uDD58\uD83C\uDD5D",
            "\uD83C\uDD70\uD83C\uDD73\uD83C\uDD7C\uD83C\uDD78\uD83C\uDD7D",
            "Admin\u30C4",
            "\u30C4Admin\u30C4",
            "\u4E97Admin\u4E97",
            "Akun Dihapus\u30C4",
            "Admins",
            "Superadmin",
            "Super Admin",
            "Administrator",
            "Moderator",
            "Moderators",
            "Tim Moderasi",
            "M0derator",
            "Staf",
            "Staff",
            "\$taff Keuangan",
            "Customer Service",
            "CustomerCare",
            "Customer Support",
            // The deleted-account label.
            "Akun Dihapus",
            "AKUN  DIHAPUS",
            "akun-dihapus.",
            "Akun Dihapus 2",
            "Deleted User",
            "Deleted Account",
            // General words: the whole name.
            "Official",
            "0fficial",
            "Oficial",
            "\u2705 Official",
            "OfficialAdmin",
            "o f f i c i a l",
            "Official \u2705",
            "Official Account",
            "Official Team",
            "Akun Official",
            "Tim Official",
            "Akun Resmi",
            "Tim Resmi",
            "Support",
            "Support 24",
            "Tim Support",
            "Support Team",
            "Team Support",
            "SupportTim Support",
            "S.u.p.p.o.r.t",
            "Official Support Team",
            "Layanan Pelanggan",
            "Pusat Bantuan",
            "Help Desk",
            "System",
            "Sistem",
            "Akun Sistem",
        )

    val allowed =
        listOf(
            "Raka Pratama",
            "Siti Nur'aini",
            "I Made Wirawan",
            "Ni Luh Ayu",
            "Nadia D. Minarti",
            "Ahmad Min",
            // A list word spread over the edge of two words.
            "Nada Mintarsih",
            "Nadia Dminto",
            "Ida D Mintarja",
            "Rania D. Min",
            "Muhammad Minhaj",
            "A. D. Mintarja",
            "Agus Tafsir",
            "S. Tafsir",
            "Linear Youssef",
            // Longer words that contain a list word.
            "Gustaf",
            "Gustaff Hariman",
            "Mustafid",
            "Stafira",
            "Adminah",
            "Admin\u0436",
            "Admin\u03BB",
            "Ekosistem Laut",
            "Sistemik",
            "Modesta",
            "Mode Rambut",
            "Moderna",
            "Administrasi",
            "Sari Administrasi",
            "Adminto",
            "Badminton Lover",
            "Moderat",
            "Moderasi Beragama",
            "Stafford",
            "Staffan",
            "Mustafa",
            "Must4f4",
            "Staf4n",
            "Supporter Persija",
            "Sistematis",
            // General words next to a real name, and given names.
            "Raka Official",
            "Official \u0623\u062D\u0645\u062F",
            "Toko Kue Official",
            "Tim Official Persija",
            "Team Rocket",
            "Resmi",
            "Resmi Wulandari",
            "Sri Resmi",
            "Tim",
            "Tim Hortono",
            "Sistem Informasi 2021",
            "Bantuan Hukum",
            "Akun Cadangan",
            "Akun Kedua Raka",
            "Deleted Scenes",
            // "near" + "you" across word edges.
            "Linear Youth",
            "Dinar Yoga",
            "Dear You",
            "Nearly You",
            "Near",
            "You",
            // No Latin letter at all.
            "\u0623\u062D\u0645\u062F",
            "\uD83D\uDC69\u200D\uD83D\uDCBB",
            "1945",
        )

    "names that imitate the brand, staff or the deleted-account label are reserved" {
        reserved.filterNot { ReservedDisplayNames.isReserved(it) }.shouldBeEmpty()
    }

    "every look-alike passes for its letter" {
        // A list word per letter, and the characters that must be read as that letter.
        val cases =
            listOf(
                Triple('a', "admin", "4@\u0251\u0430\u03B1\u1D00"),
                Triple('b', "pusat bantuan", "8\u0432\u03B2\u0299"),
                Triple('c', "customer care", "\u0441\u1D04"),
                Triple('d', "admin", "\u0501\u0111\u1D05"),
                Triple('e', "moderator", "3\u0435\u0454\u03B5\u1D07"),
                Triple('f', "staf", "\u0493\uA730"),
                Triple('g', "layanan pelanggan", "9\u0261\u0262"),
                Triple('h', "help desk", "\u043D\u04BB\u029C"),
                Triple('i', "admin", "1l!|\u0456\u03B9\u0131\u026A"),
                Triple('k', "help desk", "\u043A\u03BA\u1D0B"),
                Triple('l', "layanan pelanggan", "1i!|\u04CF\u0142\u029F"),
                Triple('m', "admin", "\u043C\u03BC\u1D0D"),
                Triple('n', "admin", "\u043F\u0438\u03B7\u03BD\u0274"),
                Triple('o', "moderator", "0\u043E\u03BF\u00F8\u1D0F"),
                Triple('p', "pusat bantuan", "\u0440\u03C1\u1D18"),
                Triple('r', "moderator", "\u0433\u044F\u0280"),
                Triple('s', "staf", "5$\u0455\uA731"),
                Triple('t', "staf", "7+\u0442\u03C4\u1D1B"),
                Triple('u', "customer care", "\u03C5\u1D1C"),
                Triple('v', "customer service", "\u03BD\u1D20"),
                Triple('y', "system", "\u0443\u04AF\u03B3\u03C5\u028F"),
            )
        val names = cases.flatMap { (letter, word, lookAlikes) -> lookAlikes.map { word.replace(letter, it) } }
        names.filterNot { ReservedDisplayNames.isReserved(it) }.shouldBeEmpty()
    }

    "ordinary names and words are not reserved" {
        allowed.filter { ReservedDisplayNames.isReserved(it) }.shouldBeEmpty()
    }

    "no two ordinary names next to each other, with or without an initial, form a reserved name" {
        val names =
            (
                "Adi Aditya Adinda Agus Ahmad Aisyah Amin Aminah Andi Anisa Arif Astuti Asti Ayu Badriah Bagas Bambang Budi " +
                    "Cahya Citra Damar Dedi Dewi Dian Dinar Dimas Dina Eka Endah Fadil Fitri Gustaf Hadi Haryadi Hasan Ida " +
                    "Indra Irfan Jamin Joko Komang Kurnia Kurniadi Lestari Made Mahmud Mimin Min Minarti Mintarja Mintarsih " +
                    "Modesta Muhammad Mustafa Nada Nadia Nia Nur Oki Putri Rachmad Rahmadi Ramadhan Rania Resmi Rini Sari " +
                    "Sinar Siska Siti Sri Suminar Surya Taufik Tafsir Triadi Utami Wahyu Wulan Yamin Yono Yoga Yogi Yunita Yusuf"
            ).split(" ")
        val pairs = names.flatMap { first -> names.flatMap { last -> listOf("$first $last", "$first D. $last", "$first$last") } }
        pairs.filter { ReservedDisplayNames.isReserved(it) }.shouldBeEmpty()
    }

    "hostile 50-character input is checked in bounded time" {
        listOf(
            "$".repeat(12) + "!".repeat(12) + "$".repeat(12) + "+".repeat(14),
            "0ff" + "!|".repeat(9) + "c" + "!|".repeat(5) + "@" + "!|".repeat(8) + "x",
            "$".repeat(16) + "+".repeat(16) + "@".repeat(17) + "x",
            "00f" + "|".repeat(12) + "c!||||!!!|@@@@@@!+!|@|||!|!++c!!|$!",
            "@".repeat(50),
            "!".repeat(50),
            "!@".repeat(25),
            "offic" + "!".repeat(15) + "@".repeat(15) + "!".repeat(15),
            "official".repeat(6) + "x",
            "nearyo".repeat(8),
            "a ".repeat(25),
            "s$5 ".repeat(12),
            "support" + "+".repeat(42) + "x",
            "${"system".repeat(8)}x",
        ).forEach { name ->
            // The fastest of three, so a pause of a busy machine does not count.
            val millis = (1..3).minOf { measureTime { ReservedDisplayNames.isReserved(name) }.inWholeMilliseconds }
            withClue(name) { millis shouldBeLessThan 200L }
        }
    }

    // `auth-signup`: the signup display name is the generated username, so the word list must never yield a reserved one.
    "no name the signup generator builds from its word list is reserved" {
        val words = WordPairResource.loadFromClasspath()
        val pairs = words.adjectives.flatMap { adjective -> words.nouns.map { noun -> "${adjective}_$noun" } }
        val names = pairs + pairs.flatMap { pair -> words.modifiers.map { "${pair}_$it" } } + pairs.map { "${it}_57413" }
        names.filter { ReservedDisplayNames.isReserved(it) }.shouldBeEmpty()
    }
})
