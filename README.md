<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="UTF-8">
  <meta name="viewport" content="width=device-width, initial-scale=1.0">
  <title>My AI Chat App</title>
  <style>
    body { font-family: Arial, sans-serif; background: #1e1e2e; color: white; display: flex; flex-direction: column; height: 100vh; margin: 0; }
    #chat-box { flex: 1; padding: 20px; overflow-y: auto; display: flex; flex-direction: column; gap: 10px; }
    .msg { padding: 10px 15px; border-radius: 10px; max-width: 75%; line-height: 1.4; }
    .user { background: #007bff; align-self: flex-end; }
    .ai { background: #2e2e3e; align-self: flex-start; }
    #input-area { display: flex; padding: 15px; background: #181825; gap: 10px; }
    input { flex: 1; padding: 12px; border-radius: 8px; border: none; outline: none; font-size: 16px; }
    button { padding: 12px 20px; background: #28a745; color: white; border: none; border-radius: 8px; cursor: pointer; font-size: 16px; }
    button:hover { background: #218838; }
  </style>
</head>
<body>

  <div id="chat-box">
    <div class="msg ai">Hello! Main aapka AI assistant hoon. Mujhse kuch bhi poochein!</div>
  </div>

  <div id="input-area">
    <input type="text" id="user-input" placeholder="Apna sawal yahan likhein..." onkeypress="if(event.key==='Enter') sendMessage()">
    <button onclick="sendMessage()">Send</button>
  </div>

  <script>
    // Yahan apni free Gemini API Key dalein (Google AI Studio se lein)
    const API_KEY = "YOUR_GEMINI_API_KEY"; 

    async function sendMessage() {
      const input = document.getElementById("user-input");
      const chatBox = document.getElementById("chat-box");
      const text = input.value.trim();
      if (!text) return;

      // User message show karein
      chatBox.innerHTML += `<div class="msg user">${text}</div>`;
      input.value = "";
      chatBox.scrollTop = chatBox.scrollHeight;

      // Loading message
      const loadingId = "loading-" + Date.now();
      chatBox.innerHTML += `<div class="msg ai" id="${loadingId}">Soch raha hoon...</div>`;

      try {
        const response = await fetch(`https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=${API_KEY}`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({ contents: [{ parts: [{ text: text }] }] })
        });
        const data = await response.json();
        const reply = data.candidates[0].content.parts[0].text;
        document.getElementById(loadingId).innerText = reply;
      } catch (error) {
        document.getElementById(loadingId).innerText = "Error: API Key check karein ya internet connection dekhein.";
      }
      chatBox.scrollTop = chatBox.scrollHeight;
    }
  </script>
</body>
</html>
