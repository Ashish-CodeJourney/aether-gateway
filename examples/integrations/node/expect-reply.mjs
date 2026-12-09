export function expectReply(client, text) {
  if (typeof text !== 'string' || !text.startsWith('Echo: ')) {
    console.error(`${client}: unexpected reply ${JSON.stringify(text)}`);
    process.exit(1);
  }
  console.log(`${client}: ${text}`);
}
