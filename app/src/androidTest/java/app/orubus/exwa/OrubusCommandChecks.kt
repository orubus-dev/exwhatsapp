package app.orubus.exwa

import app.orubus.exwa.ui.screens.LocalCommand

internal fun verifyOrubusCommands() {
    val open=LocalCommand.parse("Please open Prince Ex chat") as LocalCommand.Conversation
    check(!open.reply && open.name=="Prince Ex" && LocalCommand.score("Prince Ex 💜",open)>0)
    check(LocalCommand.score("Princess",open)==0)
    val reply=LocalCommand.parse("reply johns message") as LocalCommand.Conversation
    check(reply.reply && reply.body.isEmpty() && LocalCommand.score("John",reply)>0)
    check(LocalCommand.parse("Reply to Sam’s message saying I’m on my way.")==
        LocalCommand.Conversation("Sam",true,"I’m on my way."))
    check(LocalCommand.parse("reply to Sam: Hi")==LocalCommand.Conversation("Sam",true,"Hi"))
    check(LocalCommand.parse("Create a cron job to send hi to all users")==LocalCommand.Schedules)
    check(LocalCommand.parse("become an account manager for Alex")==LocalCommand.Access)
    check(LocalCommand.parse("How can I open a chat?")==null)
    check(LocalCommand.parse("Explain how to reply to messages")==null)
}
