/** An error's words for under a title that already says that something went wrong: only what to do. */
export function whatToDo(message: string) {
  return message.replace(/^Something went wrong\. /, "")
}
