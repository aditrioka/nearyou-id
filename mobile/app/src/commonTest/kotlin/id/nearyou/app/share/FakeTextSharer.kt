package id.nearyou.app.share

/** Records every shared text instead of opening the platform's share menu. */
class FakeTextSharer : TextSharer {
    val shared = mutableListOf<String>()

    override fun share(text: String) {
        shared += text
    }
}
