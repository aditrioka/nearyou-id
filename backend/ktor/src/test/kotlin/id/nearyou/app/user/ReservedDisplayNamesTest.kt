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
            "\u00C1dmin",
            "A\u0336d\u0336m\u0336i\u0336n\u0336",
            "\u1D00\u1D05\u1D0D\u026A\u0274",
            "Ad\u200Dmin",
            "Administrator",
            "Moderator",
            "M0derator",
            "Staf",
            "Staff",
            "\$taff Keuangan",
            "Customer Service",
            "CustomerCare",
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
            "o f f i c i a l",
            "Official \u2705",
            "Official Account",
            "Akun Resmi",
            "Tim Resmi",
            "Support",
            "Support 24",
            "Tim Support",
            "Support Team",
            "S.u.p.p.o.r.t",
            "Official Support Team",
            "Layanan Pelanggan",
            "Pusat Bantuan",
            "Help Desk",
            "System",
            "Sistem",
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
            "Stafford",
            "Staffan",
            "Mustafa",
            "Must4f4",
            "Staf4n",
            "Supporter Persija",
            "Sistematis",
            // General words next to a real name, and given names.
            "Raka Official",
            "Toko Kue Official",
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
            withClue(name) { measureTime { ReservedDisplayNames.isReserved(name) }.inWholeMilliseconds shouldBeLessThan 1_000L }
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
