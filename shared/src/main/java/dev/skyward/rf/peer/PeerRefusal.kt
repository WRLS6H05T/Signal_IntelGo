package dev.skyward.rf.peer

/**
 * What the asking phone is told when the device that has a drive will not send it.
 *
 * The device with the drive could refuse it in two ways and said neither: its library is kept on
 * your own devices, or the session file has gone. Both returned from the send path in silence, so
 * the asking phone waited out its twenty seconds and reported that the other device had not sent
 * the drive - the same line it shows for a request that never made it across the link. A refusal
 * and a lost request looked identical from the end that could not tell them apart.
 *
 * So a refusal travels as data ([PeerProtocol.Message.refuse]) with the words both cards show, and
 * the asking side stops waiting the moment it arrives. The words live here because they are the
 * one thing the user reads to decide which end to go and look at.
 */
object PeerRefusal {

    /**
     * Why the drive library did not open, in a sentence both ends can show.
     *
     * [shareMode] is the refusing phone's own choice: a phone set to a friend never hands over its
     * drives, whether or not the file is still there, so that is the honest answer to give.
     */
    fun libraryWhy(shareMode: String): String =
        if (shareMode == PeerProtocol.SHARE_FRIEND) {
            "the phone that has it is set to share with a friend, so its drives stay there"
        } else {
            "the drive is no longer on the phone that offered it"
        }

    /**
     * Whether [refuse] answers the drive this phone is waiting on, so the wait can end.
     *
     * Only the drive that was asked for ends it: a refusal for some other drive is still worth
     * showing, but it must not cancel a fetch that is still owed an answer.
     */
    fun answers(awaiting: String, refuse: String): Boolean =
        awaiting.isNotBlank() && awaiting == refuse
}
