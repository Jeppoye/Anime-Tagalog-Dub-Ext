// Use an integer for version numbers
version = 1

cloudstream {
    // All of these properties are optional
    description = "Watch Tagalog-dubbed anime from SenpaiTambayan"
    authors = listOf("JeppoyeTelenCagnaan")

    /**
     * Status int as one of the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta-only
     */
    status = 1 // Will be 3 if unspecified

    tvTypes = listOf("Anime")
    iconUrl = "https://www.google.com/s2/favicons?domain=senpaitambayan.online&sz=%size%"

    isCrossPlatform = true
}
