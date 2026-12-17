(function () {
  'use strict';
  var form = document.getElementById('loginForm');
  var button = document.getElementById('loginBtn');
  var errorBox = document.getElementById('errorBox');

  function showError(message) {
    errorBox.textContent = message;
    errorBox.classList.remove('hidden');
  }

  form.addEventListener('submit', async function (e) {
    e.preventDefault();
    errorBox.classList.add('hidden');
    button.disabled = true;
    button.textContent = '登录中…';
    try {
      await API.post('/api/auth/login', {
        username: document.getElementById('username').value.trim(),
        password: document.getElementById('password').value
      });
      window.location.href = window.appPath('console.html');
    } catch (err) {
      showError(err.message);
      button.disabled = false;
      button.textContent = '登录';
    }
  });
})();
