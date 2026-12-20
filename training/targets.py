"""Select model outputs while retaining all earlier messages as prompt context."""


def is_target(message):
    return message["role"] == "assistant" and message.get("train") is not False
